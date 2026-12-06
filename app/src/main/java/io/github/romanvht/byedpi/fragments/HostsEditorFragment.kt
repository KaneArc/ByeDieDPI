package io.github.romanvht.byedpi.fragments

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.AdapterView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.activities.FileActivity
import io.github.romanvht.byedpi.adapters.ListRowAdapter
import io.github.romanvht.byedpi.data.HostEntry
import io.github.romanvht.byedpi.utility.HostsUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Custom DNS rules: host mappings, blocked hosts and allowed hosts. Changes apply without restart. */
class HostsEditorFragment : Fragment() {
    private lateinit var adapter: ListRowAdapter<HostEntry>
    private lateinit var emptyView: TextView
    private var entries = mutableListOf<HostEntry>()

    private val importLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data ?: return@registerForActivityResult
        if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
        importFrom(data)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.list_editor, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.menu_hosts, menu)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
                R.id.action_import_hosts -> {
                    importLauncher.launch(
                        Intent(requireContext(), FileActivity::class.java)
                            .putExtra(FileActivity.EXTRA_MODE, FileActivity.MODE_OPEN)
                            .putExtra(FileActivity.EXTRA_TYPE, FileActivity.TYPE_HOSTS)
                    )
                    true
                }
                R.id.action_clear_hosts -> {
                    confirmClear()
                    true
                }
                else -> false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)

        view.findViewById<TextView>(R.id.add_title).setText(R.string.hosts_add)
        view.findViewById<TextView>(R.id.add_summary).setText(R.string.hosts_add_summary)
        view.findViewById<View>(R.id.add_button).setOnClickListener { showEntryDialog(null) }
        emptyView = view.findViewById<TextView>(R.id.empty_view).apply { setText(R.string.hosts_empty) }

        adapter = ListRowAdapter(
            title = { title(it) },
            subtitle = { typeLabel(it.type) },
            onClick = { showActions(it) },
        )
        view.findViewById<RecyclerView>(R.id.list_recycler).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@HostsEditorFragment.adapter
        }

        entries = HostsUtils.load(requireContext()).toMutableList()
        render()
    }

    private fun title(entry: HostEntry): String =
        if (entry.type == HostEntry.Type.MAP) "${entry.host} → ${entry.address}" else entry.host

    private fun typeLabel(type: HostEntry.Type): String = getString(
        when (type) {
            HostEntry.Type.MAP -> R.string.hosts_type_map
            HostEntry.Type.BLOCK -> R.string.hosts_type_block
            HostEntry.Type.ALLOW -> R.string.hosts_type_allow
        }
    )

    private fun render() {
        adapter.submit(entries.toList())
        emptyView.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun save() {
        HostsUtils.save(requireContext(), entries)
        render()
    }

    private fun showActions(entry: HostEntry) {
        AlertDialog.Builder(requireContext())
            .setTitle(entry.host)
            .setItems(arrayOf(getString(R.string.hosts_edit), getString(R.string.hosts_delete))) { _, which ->
                when (which) {
                    0 -> showEntryDialog(entry)
                    1 -> {
                        entries.remove(entry)
                        save()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showEntryDialog(existing: HostEntry?) {
        val context = requireContext()
        val types = HostEntry.Type.entries

        val typeSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, types.map { typeLabel(it) })
            setSelection(types.indexOf(existing?.type ?: HostEntry.Type.MAP))
        }
        val host = EditText(context).apply {
            hint = getString(R.string.hosts_host_hint)
            setText(existing?.host.orEmpty())
            setSingleLine()
        }
        val address = EditText(context).apply {
            hint = getString(R.string.hosts_address_hint)
            setText(existing?.address.orEmpty())
            setSingleLine()
        }
        typeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                address.visibility = if (types[position] == HostEntry.Type.MAP) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(typeSpinner)
            addView(host)
            addView(address)
        }

        AlertDialog.Builder(context)
            .setTitle(if (existing == null) R.string.hosts_add else R.string.hosts_edit)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val type = types[typeSpinner.selectedItemPosition]
                val name = host.text.toString().trim().lowercase()
                val ip = address.text.toString().trim()
                if (!HostsUtils.isValidHost(name)) {
                    Toast.makeText(context, R.string.hosts_invalid_host, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (type == HostEntry.Type.MAP && !HostsUtils.isValidAddress(ip)) {
                    Toast.makeText(context, R.string.hosts_invalid_address, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val entry = HostEntry(type, name, if (type == HostEntry.Type.MAP) ip else "")
                val index = if (existing == null) -1 else entries.indexOf(existing)
                if (index >= 0) entries[index] = entry else entries.add(entry)
                save()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClear() {
        if (entries.isEmpty()) return
        AlertDialog.Builder(requireContext())
            .setMessage(R.string.hosts_clear_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                entries.clear()
                save()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun importFrom(data: Intent) {
        val context = requireContext().applicationContext
        val uri = data.data
        val path = data.getStringExtra(FileActivity.EXTRA_PATH)
        viewLifecycleOwner.lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) {
                try {
                    val text = when {
                        uri != null -> context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        path != null -> File(path).readText()
                        else -> null
                    }
                    if (text == null) -1 else HostsUtils.importText(context, text)
                } catch (_: Exception) {
                    -1
                }
            }
            if (added < 0) {
                Toast.makeText(context, R.string.hosts_import_failed, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, context.getString(R.string.hosts_imported, added), Toast.LENGTH_SHORT).show()
                if (isAdded) {
                    entries = HostsUtils.load(context).toMutableList()
                    render()
                }
            }
        }
    }
}
