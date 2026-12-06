package io.github.romanvht.byedpi.adapters

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R

/** Two line rows with an optional checkbox, used by the DNS server, blocklist and hosts editors. */
class ListRowAdapter<T>(
    private val title: (T) -> String,
    private val subtitle: (T) -> String,
    private val isChecked: ((T) -> Boolean)? = null,
    private val onToggle: ((T) -> Unit)? = null,
    private val onClick: (T) -> Unit,
) : RecyclerView.Adapter<ListRowAdapter.ViewHolder>() {
    private var items: List<T> = emptyList()

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val content: View = view.findViewById(R.id.list_content)
        val name: TextView = view.findViewById(R.id.list_name)
        val details: TextView = view.findViewById(R.id.list_count)
        val checkBox: CheckBox = view.findViewById(R.id.list_checkbox)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<T>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_domain_list, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.name.text = title(item)
        holder.details.text = subtitle(item)
        holder.content.setOnClickListener { onClick(item) }

        holder.checkBox.setOnClickListener(null)
        if (isChecked == null) {
            holder.checkBox.visibility = View.GONE
        } else {
            holder.checkBox.visibility = View.VISIBLE
            holder.checkBox.isChecked = isChecked.invoke(item)
            holder.checkBox.setOnClickListener { onToggle?.invoke(item) }
        }
    }

    override fun getItemCount(): Int = items.size
}
