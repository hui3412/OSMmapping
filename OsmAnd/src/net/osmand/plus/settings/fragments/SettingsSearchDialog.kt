package net.osmand.plus.settings.fragments

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.helpers.AndroidUiHelper
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import kotlin.concurrent.thread

/** Full-screen search over every setting. Shown from the main settings page, which opens the chosen result. */
class SettingsSearchDialog : DialogFragment() {

	private val app get() = requireContext().applicationContext as OsmandApplication
	private var night = false
	private var query = ""
	private var results: List<SettingsSearchItem> = emptyList()

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.APP)
		val context = requireContext()
		query = savedInstanceState?.getString(QUERY) ?: query
		var index: List<SettingsSearchItem> = emptyList()
		val secondary = ColorUtilities.getSecondaryTextColor(context, night)
		val adapter = ResultsAdapter()
		val empty = TextView(context).apply {
			setText(R.string.settings_search_empty)
			textSize = 15f
			gravity = Gravity.CENTER
			setTextColor(secondary)
			setPadding(dp(24), dp(40), dp(24), 0)
			visibility = View.GONE
		}
		val input = EditText(context).apply {
			setHint(R.string.settings_search_hint)
			background = null
			textSize = 17f
			isSingleLine = true
			imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
			setTextColor(ColorUtilities.getPrimaryTextColor(context, night))
			setHintTextColor(secondary)
			setPaddingRelative(dp(8), 0, 0, 0)
			setText(query)
			setSelection(query.length)
		}
		fun refresh() {
			query = input.text.toString()
			results = SettingsSearch.find(index, query)
			empty.visibility = if (index.isNotEmpty() && results.isEmpty() && query.isNotBlank()) View.VISIBLE else View.GONE
			adapter.notifyDataSetChanged()
		}
		input.addTextChangedListener { refresh() }
		val mapActivity = requireActivity() as MapActivity
		val application = app
		thread(name = "settings-search") {
			val found = SettingsSearch.index(application, context)
			input.post {
				if (isAdded) {
					index = found + SettingsSearch.mapAppearance(mapActivity)
					refresh()
				}
			}
		}
		val field = LinearLayout(context).apply {
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(12), 0, dp(12), 0)
			background = GradientDrawable().apply {
				setColor(ColorUtilities.getColor(context,
					if (night) R.color.search_field_background_dark else R.color.search_field_background_light))
				cornerRadius = dp(12).toFloat()
			}
			addView(ImageView(context).apply {
				setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_search_dark, secondary))
			}, LinearLayout.LayoutParams(dp(20), dp(20)))
			addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
		}
		val bar = LinearLayout(context).apply {
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(16), dp(8), dp(4), dp(8))
			addView(field, LinearLayout.LayoutParams(0, dp(44), 1f))
			addView(TextView(context).apply {
				setText(R.string.shared_string_cancel)
				textSize = 16f
				gravity = Gravity.CENTER
				setTextColor(ColorUtilities.getActiveColor(context, night))
				setPadding(dp(12), 0, dp(12), 0)
				setOnClickListener { dismiss() }
			}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
		}
		val page = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(ColorUtilities.getActivityBgColor(context, night))
			addView(bar)
			addView(empty)
			addView(RecyclerView(context).apply {
				layoutManager = LinearLayoutManager(context)
				this.adapter = adapter
			}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
		}
		ViewCompat.setOnApplyWindowInsetsListener(page) { view, insets ->
			val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
				or WindowInsetsCompat.Type.ime())
			view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
			insets
		}
		return Dialog(context, if (night) R.style.OsmandDarkTheme else R.style.OsmandLightTheme).apply {
			requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
			setContentView(page)
			window?.let {
				it.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
				AndroidUiHelper.setStatusBarColor(it, ColorUtilities.getActivityBgColor(context, night))
			}
			setOnShowListener {
				input.requestFocus()
				input.post {
					(context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
						.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
				}
			}
		}
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putString(QUERY, query)
		super.onSaveInstanceState(outState)
	}

	private inner class ResultsAdapter : RecyclerView.Adapter<ResultHolder>() {
		override fun getItemCount() = results.size

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ResultHolder {
			val context = parent.context
			val title = TextView(context).apply {
				textSize = 17f
				setTextColor(ColorUtilities.getPrimaryTextColor(context, night))
			}
			val place = TextView(context).apply {
				textSize = 13f
				maxLines = 2
				ellipsize = TextUtils.TruncateAt.END
				setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
			}
			val row = LinearLayout(context).apply {
				orientation = LinearLayout.VERTICAL
				setPadding(dp(16), dp(10), dp(16), dp(10))
				layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
					.apply { setMargins(dp(16), 0, dp(16), dp(6)) }
				background = GradientDrawable().apply {
					setColor(ColorUtilities.getListBgColor(context, night))
					cornerRadius = dp(12).toFloat()
				}
				addView(title)
				addView(place)
			}
			return ResultHolder(row, title, place)
		}

		override fun onBindViewHolder(holder: ResultHolder, position: Int) {
			val item = results[position]
			holder.title.text = item.title
			// A setting of one travel mode says which mode it opens for
			holder.place.text = listOfNotNull(item.place, item.mode?.toHumanString()?.takeIf { it != item.title },
				item.summary).filter { it.isNotEmpty() }.joinToString(" · ")
			holder.itemView.setOnClickListener {
				val owner = parentFragment as? MainSettingsFragment
				dismiss()
				owner?.openSearchResult(item)
			}
		}
	}

	private class ResultHolder(view: View, val title: TextView, val place: TextView) : RecyclerView.ViewHolder(view)

	private fun dp(value: Int) = AndroidUtils.dpToPx(requireContext(), value.toFloat())

	companion object {
		private const val TAG = "SettingsSearchDialog"
		private const val QUERY = "query"

		@JvmStatic
		fun show(manager: FragmentManager) {
			if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) SettingsSearchDialog().show(manager, TAG)
		}
	}
}
