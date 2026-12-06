package io.github.romanvht.byedpi.fragments

import android.content.SharedPreferences
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.adapters.ListRowAdapter
import io.github.romanvht.byedpi.core.dns.DnsMessage
import io.github.romanvht.byedpi.core.dns.DnsTransport
import io.github.romanvht.byedpi.data.DnsServer
import io.github.romanvht.byedpi.utility.getDnsServers
import io.github.romanvht.byedpi.utility.getPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Upstream DNS servers: the first enabled one is the primary, the following ones are fallbacks. */
class DnsServersFragment : Fragment() {
    private lateinit var adapter: ListRowAdapter<DnsServer>
    private lateinit var prefs: SharedPreferences
    private var servers = mutableListOf<DnsServer>()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.list_editor, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = requireContext().getPreferences()

        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.menu_dns_servers, menu)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
                R.id.action_test_servers -> {
                    testServers()
                    true
                }
                R.id.action_reset_servers -> {
                    servers = DnsServer.DEFAULTS.toMutableList()
                    save()
                    true
                }
                else -> false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)

        view.findViewById<TextView>(R.id.add_title).setText(R.string.dns_server_add)
        view.findViewById<TextView>(R.id.add_summary).setText(R.string.dns_server_add_summary)
        view.findViewById<View>(R.id.add_button).setOnClickListener { showAddDialog() }

        adapter = ListRowAdapter(
            title = { it.describe() },
            subtitle = { role(it) },
            isChecked = { it.enabled },
            onToggle = { server -> replace(server, server.copy(enabled = !server.enabled)) },
            onClick = { showActions(it) },
        )
        view.findViewById<RecyclerView>(R.id.list_recycler).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@DnsServersFragment.adapter
        }

        servers = prefs.getDnsServers().toMutableList()
        adapter.submit(servers.toList())
    }

    private fun role(server: DnsServer): String {
        if (!server.enabled) return getString(R.string.dns_server_disabled)
        return if (servers.firstOrNull { it.enabled } === server) {
            getString(R.string.dns_server_primary)
        } else {
            getString(R.string.dns_server_fallback)
        }
    }

    private fun save() {
        prefs.edit { putString("dns_servers", DnsServer.serializeList(servers)) }
        adapter.submit(servers.toList())
    }

    private fun replace(old: DnsServer, new: DnsServer) {
        val index = servers.indexOfFirst { it === old }
        if (index < 0) return
        servers[index] = new
        save()
    }

    private fun showActions(server: DnsServer) {
        val items = arrayOf(
            getString(R.string.dns_server_move_up),
            getString(R.string.dns_server_move_down),
            getString(R.string.dns_server_edit),
            getString(R.string.dns_server_delete),
        )
        AlertDialog.Builder(requireContext())
            .setTitle(server.describe())
            .setItems(items) { _, which ->
                val index = servers.indexOfFirst { it === server }
                when (which) {
                    0 -> if (index > 0) {
                        servers.add(index - 1, servers.removeAt(index))
                        save()
                    }
                    1 -> if (index in 0 until servers.size - 1) {
                        servers.add(index + 1, servers.removeAt(index))
                        save()
                    }
                    2 -> showEditDialog(server)
                    3 -> {
                        servers.removeAt(index)
                        save()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAddDialog() {
        val presets = DnsServer.PRESETS
        val items = (presets.map { it.first } + getString(R.string.dns_server_custom)).toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.dns_server_add)
            .setItems(items) { _, which ->
                if (which < presets.size) {
                    servers.add(presets[which].second)
                    save()
                } else {
                    showEditDialog(null)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showEditDialog(server: DnsServer?) {
        val input = EditText(requireContext()).apply {
            setText(server?.copy(enabled = true)?.toSpec().orEmpty())
            hint = getString(R.string.dns_server_hint)
            setSingleLine()
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(requireContext()).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.dns_server_edit)
            .setMessage(R.string.dns_server_format)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val parsed = DnsServer.parse(input.text.toString())
                if (parsed == null) {
                    Toast.makeText(requireContext(), R.string.dns_server_invalid, Toast.LENGTH_SHORT).show()
                } else if (server == null) {
                    servers.add(parsed)
                    save()
                } else {
                    replace(server, parsed.copy(enabled = server.enabled))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun testServers() {
        val active = servers.filter { it.enabled }
        if (active.isEmpty()) return
        Toast.makeText(requireContext(), R.string.dns_servers_testing, Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                active.joinToString("\n") { "${it.describe()}: ${measure(it)}" }
            }
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.dns_servers_test)
                .setMessage(report)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun measure(server: DnsServer): String {
        val transport = DnsTransport(null, 0, 5000)
        return try {
            val start = SystemClock.elapsedRealtime()
            transport.query(server, DnsMessage.buildQuery("example.com"))
            "${SystemClock.elapsedRealtime() - start} ms"
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        } finally {
            transport.close()
        }
    }
}
