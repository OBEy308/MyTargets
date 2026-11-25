/*
 * Copyright (C) 2026 MyTargets contributors
 *
 * This file is part of MyTargets.
 *
 * MyTargets is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2
 * as published by the Free Software Foundation.
 *
 * MyTargets is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 */

package de.dreier.mytargets.features.detection

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.registration.FaceCandidate

/**
 * The photo fitted into the view with a circle around each candidate disc
 * (face-choice design, "Die Auswahl"). Any tap on the photo is passed on
 * relative to it, inside a circle or not; a tap on the bars does nothing.
 */
@SuppressLint("ViewConstructor")
class FaceChooserView(
    context: Context,
    private val photo: Bitmap,
    private val candidates: List<FaceCandidate>,
    private val onTap: (Vec2) -> Unit
) : View(context) {

    private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(0, 230, 255)
        strokeWidth = 4f * resources.displayMetrics.density
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // As wide as the dialog allows, as high as the photo's aspect wants, at most 70 % of the screen.
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val wanted = width.toDouble() * photo.height / photo.width
        val cap = 0.7 * resources.displayMetrics.heightPixels
        setMeasuredDimension(width, minOf(wanted, cap).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val fitted = FaceChooserGeometry.fitted(photo.width, photo.height, width, height)
        val rect = RectF(
            fitted.left.toFloat(), fitted.top.toFloat(),
            (fitted.left + fitted.width).toFloat(), (fitted.top + fitted.height).toFloat()
        )
        canvas.drawBitmap(photo, null, rect, bitmapPaint)
        for (c in candidates) {
            canvas.drawCircle(
                (fitted.left + c.centre.x * fitted.width).toFloat(),
                (fitted.top + c.centre.y * fitted.height).toFloat(),
                // The radius is relative to the photo's width; a little margin keeps the gold visible.
                (1.15 * c.radius * fitted.width).toFloat() + circle.strokeWidth,
                circle
            )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            FaceChooserGeometry.relativeTap(
                event.x.toDouble(), event.y.toDouble(), photo.width, photo.height, width, height
            )?.let(onTap)
        }
        return true
    }
}
