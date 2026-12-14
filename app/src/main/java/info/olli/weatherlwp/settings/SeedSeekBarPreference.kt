package info.olli.weatherlwp.settings

import android.content.Context
import android.text.InputType
import android.util.AttributeSet
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import info.olli.weatherlwp.R

/**
 * SeekBarPreference for the landscape seed that also lets users tap the row
 * to enter an exact numeric seed (e.g. 693) via a dialog.
 */
class SeedSeekBarPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.seekBarPreferenceStyle,
    defStyleRes: Int = 0
) : SeekBarPreference(context, attrs, defStyleAttr, defStyleRes) {

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.setOnClickListener {
            showSeedInputDialog()
        }
    }

    private fun showSeedInputDialog() {
        val ctx = context
        val density = ctx.resources.displayMetrics.density
        val hPad = (24 * density).toInt()
        val vPad = (8 * density).toInt()

        val editText = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(value.toString())
            setSelection(text.length)
            hint = "$min–$max"
        }

        val container = FrameLayout(ctx).apply {
            setPadding(hPad, vPad, hPad, 0)
            addView(editText)
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.seed_input_dialog_title)
            .setMessage(ctx.getString(R.string.seed_input_dialog_message, min, max))
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val entered = editText.text.toString().trim().toIntOrNull()
                if (entered == null || entered < min || entered > max) {
                    Toast.makeText(
                        ctx,
                        ctx.getString(R.string.toast_seed_invalid, min, max),
                        Toast.LENGTH_SHORT
                    ).show()
                } else if (callChangeListener(entered)) {
                    value = entered
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
