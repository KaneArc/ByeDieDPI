package io.github.romanvht.byedpi.fragments

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.adapters.ListRowAdapter
import io.github.romanvht.byedpi.data.FilterList
import io.github.romanvht.byedpi.utility.DnsListUtils
import io.github.romanvht.byedpi.utility.DnsStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Blocklists: enable, add by URL, remove and update. */
class DnsFilterListsFragment : Fragment() {
    private lateinit var adapter: ListRowAdapter<FilterList>

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.list_editor, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.menu_dns_lists, menu)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
                R.id.action_update_lists -> {
                    updateAll()
                    true
                }
                R.id.action_reset_filter_lists -> {
                    DnsListUtils.resetToDefaults(requireContext())
                    refresh()
                    true
                }
                else -> false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)

        view.findViewById<TextView>(R.id.add_title).setText(R.string.dns_list_add)
        view.findViewById<TextView>(R.id.add_summary).setText(R.string.dns_list_add_summary)
        view.findViewById<View>(R.id.add_button).setOnClickListener { showAddDialog() }

        adapter = ListRowAdapter(
            title = { it.name },
            subtitle = { details(it) },
            isChecked = { it.isActive },
            onToggle = { toggle(it) },
            onClick = { showActions(it) },
        )
        view.findViewById<RecyclerView>(R.id.list_recycler).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@DnsFilterListsFragment.adapter
        }
        refresh()
    }

    private fun details(list: FilterList): String {
        list.error?.let { return getString(R.string.dns_list_error, it) }
        val exists = DnsStorage.listFile(requireContext(), list.id).exists()
        if (!exists) return getString(R.string.dns_list_not_downloaded)
        val updated = DateUtils.getRelativeTimeSpanString(list.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        val parts = listOfNotNull(
            list.category.takeIf { it.isNotBlank() },
            getString(R.string.dns_list_domains, list.count),
            getString(R.string.dns_list_updated, updated),
        )
        return parts.joinToString(" · ")
    }

    private fun refresh() {
        adapter.submit(DnsListUtils.getLists(requireContext()))
    }

    private fun toggle(list: FilterList) {
        val context = requireContext().applicationContext
        val enable = !list.isActive
        DnsListUtils.updateList(context, list.id) { it.copy(isActive = enable) }
        refresh()
        if (enable && !DnsStorage.listFile(context, list.id).exists()) updateOne(list.id)
    }

    private fun showActions(list: FilterList) {
        val actions = mutableListOf(getString(R.string.dns_list_update_now))
        if (!list.isBuiltIn) actions.add(getString(R.string.dns_list_delete))
        AlertDialog.Builder(requireContext())
            .setTitle(list.name)
            .setMessage(list.url)
            .setItems(actions.toTypedArray()) { _, which ->
                when (which) {
                    0 -> updateOne(list.id)
                    1 -> {
                        DnsListUtils.removeList(requireContext(), list.id)
                        refresh()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAddDialog() {
        val context = requireContext()
        val name = EditText(context).apply {
            hint = getString(R.string.dns_list_name)
            setSingleLine()
        }
        val url = EditText(context).apply {
            hint = getString(R.string.dns_list_url)
            setSingleLine()
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(name)
            addView(url)
        }
        AlertDialog.Builder(context)
            .setTitle(R.string.dns_list_add)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val address = url.text.toString().trim()
                val valid = address.startsWith("http://", true) || address.startsWith("https://", true) ||
                        address.startsWith("file://", true)
                if (!valid) {
                    Toast.makeText(context, R.string.dns_list_invalid_url, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val title = name.text.toString().trim().ifEmpty { address.substringAfter("://").substringBefore('/') }
                DnsListUtils.addList(context, title, address)
                refresh()
                DnsListUtils.getLists(context).lastOrNull()?.let { updateOne(it.id) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateOne(id: String) {
        val context = requireContext().applicationContext
        Toast.makeText(context, R.string.dns_lists_updating, Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                DnsListUtils.getLists(context).firstOrNull { it.id == id }?.let { list ->
                    val result = DnsListUtils.download(context, list)
                    DnsListUtils.updateList(context, id) { result }
                }
            }
            if (isAdded) refresh()
        }
    }

    private fun updateAll() {
        val context = requireContext().applicationContext
        Toast.makeText(context, R.string.dns_lists_updating, Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) { DnsListUtils.updateAll(context, force = true) }
            Toast.makeText(context, context.getString(R.string.dns_lists_updated, count), Toast.LENGTH_SHORT).show()
            if (isAdded) refresh()
        }
    }
}
