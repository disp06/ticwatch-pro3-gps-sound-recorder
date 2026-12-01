package com.ticwatch.recorder

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.ticwatch.recorder.data.Recording
import com.ticwatch.recorder.data.RecordingRepository
import com.ticwatch.recorder.util.Formatters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** On-watch library: list, rename, delete recordings; tap to open the player. */
class LibraryActivity : Activity() {

    private val items = ArrayList<Recording>()
    private lateinit var adapter: LibraryAdapter
    private lateinit var emptyText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)
        emptyText = findViewById(R.id.library_empty)
        val listView = findViewById<ListView>(R.id.library_list)
        adapter = LibraryAdapter()
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val rec = items.getOrNull(position) ?: return@setOnItemClickListener
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_PATH, rec.file.absolutePath)
            )
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            items.getOrNull(position)?.let { showItemMenu(it) }
            true
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        Thread {
            val fresh = RecordingRepository.list(this)
            runOnUiThread {
                items.clear()
                items.addAll(fresh)
                adapter.notifyDataSetChanged()
                emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
        }.start()
    }

    private fun showItemMenu(recording: Recording) {
        val options = arrayOf(
            getString(R.string.action_rename),
            getString(R.string.action_delete),
            getString(R.string.action_cancel)
        )
        AlertDialog.Builder(this)
            .setTitle(recording.displayName)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showRenameDialog(recording)
                    1 -> showDeleteDialog(recording)
                }
            }
            .show()
    }

    private fun showRenameDialog(recording: Recording) {
        val input = EditText(this)
        input.setText(recording.displayName)
        input.setSelection(input.text.length)
        AlertDialog.Builder(this)
            .setTitle(R.string.rename_title)
            .setView(input)
            .setPositiveButton(R.string.action_rename) { _, _ ->
                val newName = input.text.toString()
                Thread {
                    val ok = RecordingRepository.rename(recording, newName)
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (ok) R.string.renamed else R.string.name_required,
                            Toast.LENGTH_SHORT
                        ).show()
                        reload()
                    }
                }.start()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showDeleteDialog(recording: Recording) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_confirm)
            .setMessage(recording.displayName)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                Thread {
                    RecordingRepository.delete(recording)
                    runOnUiThread {
                        Toast.makeText(this, R.string.deleted, Toast.LENGTH_SHORT).show()
                        reload()
                    }
                }.start()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private inner class LibraryAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Recording = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_recording, parent, false)
            val recording = items[position]
            view.findViewById<TextView>(R.id.item_name).text = recording.displayName
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                .format(Date(recording.createdAtMs))
            view.findViewById<TextView>(R.id.item_meta).text =
                "${Formatters.elapsed(recording.durationMs)} • ${Formatters.size(recording.sizeBytes)} • $date"
            return view
        }
    }
}
