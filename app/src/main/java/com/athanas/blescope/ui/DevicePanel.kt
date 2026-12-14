package com.athanas.blescope.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.ScrollView

/** Leave space for the device list in landscape and at large font scales. */
class DevicePanel(context: Context, attrs: AttributeSet) : ScrollView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec) * 2 / 3, MeasureSpec.AT_MOST)
        } else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, limit)
    }
}
