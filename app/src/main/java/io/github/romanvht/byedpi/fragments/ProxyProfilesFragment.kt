package io.github.romanvht.byedpi.fragments

import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.adapters.ListRowAdapter
import io.github.romanvht.byedpi.core.RustNet
import io.github.romanvht.byedpi.data.UpstreamProxy
import io.github.romanvht.byedpi.utility.ProxyUtils
import io.github.romanvht.byedpi.utility.getPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Upstream HTTP, HTTPS and SOCKS5 proxies and the apps and domains that use them. */
class ProxyProfilesFragment : Fragment() {
    private lateinit var adapter: ListRowAdapter<UpstreamProxy>
    private lateinit var prefs: SharedPreferences
    private lateinit var emptyView: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.list_editor, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = requireContext().getPreferences()

        view.findViewById<TextView>(R.id.add_title).setText(R.string.proxy_add)
        view.findViewById<TextView>(R.id.add_summary).setText(R.string.proxy_add_summary)
        view.findViewById<View>(R.id.add_button).setOnClickListener { showEditDialog(null) }
        emptyView = view.findViewById<TextView>(R.id.empty_view).apply { setText(R.string.proxy_empty) }

        adapter = ListRowAdapter(
            title = { it.name },
            subtitle = { details(it) },
            isChecked = { it.enabled },
            onToggle = { save(it.copy(enabled = !it.enabled)) },
            onClick = { showActions(it) },
        )
        view.findViewById<RecyclerView>(R.id.list_recycler).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@ProxyProfilesFragment.adapter
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val profiles = ProxyUtils.getProfiles(requireContext())
        adapter.submit(profiles)
        emptyView.visibility = if (profiles.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun save(profile: UpstreamProxy) {
        ProxyUtils.upsert(requireContext(), profile)
        refresh()
    }

    private fun details(profile: UpstreamProxy): String = getString(
        R.string.proxy_details,
        profile.type.label,
        "${profile.host}:${profile.port}",
        ProxyUtils.getApps(prefs, profile.id).size,
        profile.domains.size,
    )

    private fun showActions(profile: UpstreamProxy) {
        val items = arrayOf(
            getString(R.string.proxy_edit),
            getString(R.string.proxy_apps),
            getString(R.string.proxy_domains),
            getString(R.string.proxy_test),
            getString(R.string.proxy_delete),
        )
        AlertDialog.Builder(requireContext())
            .setTitle(profile.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showEditDialog(profile)
                    1 -> openApps(profile)
                    2 -> showDomainsDialog(profile)
                    3 -> test(profile)
                    4 -> {
                        ProxyUtils.remove(requireContext(), profile.id)
                        refresh()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openApps(profile: UpstreamProxy) {
        val fragment = AppSelectionFragment().apply {
            arguments = Bundle().apply { putString(AppSelectionFragment.ARG_PREF_KEY, ProxyUtils.appsKey(profile.id)) }
        }
        parentFragmentManager.beginTransaction()
            .replace(R.id.settings, fragment)
            .addToBackStack(null)
            .commit()
    }

    private fun showDomainsDialog(profile: UpstreamProxy) {
        val input = EditText(requireContext()).apply {
            setText(profile.domains.joinToString("\n"))
            hint = getString(R.string.proxy_domains_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            gravity = android.view.Gravity.TOP
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.proxy_domains)
            .setMessage(R.string.proxy_domains_summary)
            .setView(framed(input))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val domains = input.text.toString().lines()
                    .map { it.trim().lowercase().removePrefix("*.").trim('.') }
                    .filter { it.isNotEmpty() }
                    .distinct()
                save(profile.copy(domains = domains))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showEditDialog(existing: UpstreamProxy?) {
        val context = requireContext()
        val types = UpstreamProxy.Type.entries

        val name = field(R.string.proxy_name, existing?.name.orEmpty())
        val type = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, types.map { it.label })
            setSelection(types.indexOf(existing?.type ?: UpstreamProxy.Type.SOCKS5))
        }
        val host = field(R.string.proxy_host, existing?.host.orEmpty())
        val port = field(R.string.proxy_port, existing?.port?.toString().orEmpty()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val user = field(R.string.proxy_username, existing?.username.orEmpty())
        val password = field(R.string.proxy_password, existing?.password.orEmpty()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val viaByeDpi = CheckBox(context).apply {
            setText(R.string.proxy_via_byedpi)
            isChecked = existing?.viaByeDpi ?: false
        }

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            listOf(name, type, host, port, user, password, viaByeDpi).forEach { addView(it) }
        }

        AlertDialog.Builder(context)
            .setTitle(if (existing == null) R.string.proxy_add else R.string.proxy_edit)
            .setView(ScrollView(context).apply { addView(framed(body)) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val portNumber = port.text.toString().trim().toIntOrNull()
                val hostName = host.text.toString().trim()
                if (hostName.isEmpty() || hostName.any { it.isWhitespace() } || portNumber == null || portNumber !in 1..65535) {
                    Toast.makeText(context, R.string.proxy_invalid, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                save(
                    UpstreamProxy(
                        id = existing?.id ?: ProxyUtils.newId(),
                        name = name.text.toString().trim().ifEmpty { "$hostName:$portNumber" },
                        type = types[type.selectedItemPosition],
                        host = hostName,
                        port = portNumber,
                        username = user.text.toString(),
                        password = password.text.toString(),
                        viaByeDpi = viaByeDpi.isChecked,
                        enabled = existing?.enabled ?: true,
                        domains = existing?.domains.orEmpty(),
                    )
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun test(profile: UpstreamProxy) {
        val context = requireContext().applicationContext
        Toast.makeText(context, R.string.proxy_testing, Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val message = withContext(Dispatchers.IO) {
                // Direct from the app, the ByeDPI hop is only used by the running engine
                val check = RustNet.checkProxy(profile.copy(viaByeDpi = false), "example.com", 443, 8000)
                if (check.ok) {
                    context.getString(R.string.proxy_test_ok, check.millis)
                } else {
                    context.getString(R.string.proxy_test_failed, check.error)
                }
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun field(hintRes: Int, value: String) = EditText(requireContext()).apply {
        setHint(hintRes)
        setText(value)
        setSingleLine()
    }

    private fun framed(child: View): View {
        val padding = (20 * resources.displayMetrics.density).toInt()
        return LinearLayout(requireContext()).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(child, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
}
