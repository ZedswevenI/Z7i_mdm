package com.z7i.mdm.adapter

import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.z7i.mdm.databinding.ItemLauncherAppBinding

data class LauncherApp(val packageName: String, val label: String, val icon: Drawable, val updatedAt: Long)

class AppAdapter(private val open: (LauncherApp, android.view.View) -> Unit) : ListAdapter<LauncherApp, AppAdapter.Holder>(DIFF) {
    class Holder(val views: ItemLauncherAppBinding) : RecyclerView.ViewHolder(views.root) {
        init {
            // Older apps come with square pictures
            views.icon.clipToOutline = true
            views.icon.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: android.view.View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, v.width * 0.24f)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(ItemLauncherAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = getItem(position)
        holder.views.icon.setImageDrawable(app.icon)
        holder.views.label.text = app.label
        holder.views.root.setOnClickListener { open(app, holder.views.icon) }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<LauncherApp>() {
            override fun areItemsTheSame(a: LauncherApp, b: LauncherApp) = a.packageName == b.packageName
            override fun areContentsTheSame(a: LauncherApp, b: LauncherApp) = a.label == b.label && a.updatedAt == b.updatedAt
        }
    }
}
