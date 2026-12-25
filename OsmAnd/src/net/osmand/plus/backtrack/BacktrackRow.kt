package net.osmand.plus.backtrack

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import net.osmand.plus.R

/** A compact row with one fact at a fixed place: the time on the left, or the number of visits on the right. */
class BacktrackRow(context: Context, layout: Int, private val value: CharSequence) : Preference(context) {

	init {
		isPersistent = false
		layoutResource = layout
	}

	override fun onBindViewHolder(holder: PreferenceViewHolder) {
		super.onBindViewHolder(holder)
		(holder.findViewById(R.id.row_value) as? TextView)?.text = value
		// A row that opens nothing keeps the space, so the text of all rows ends at the same place
		holder.findViewById(R.id.row_chevron)?.visibility = if (isSelectable) View.VISIBLE else View.INVISIBLE
	}
}
