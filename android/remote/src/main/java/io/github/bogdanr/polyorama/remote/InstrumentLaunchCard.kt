package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import io.github.bogdanr.polyorama.remote.ui.T

/** An instrument face rather than another remote action button. Always available offline. */
class InstrumentLaunchCard(ctx:Context):View(ctx) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val path=Path()
    init {
        isClickable=true;isFocusable=true
        contentDescription=context.getString(R.string.instrument_phone_play)
        setOnClickListener { context.startActivity(Intent(context,InstrumentActivity::class.java)) }
    }
    override fun onMeasure(w:Int,h:Int) { setMeasuredDimension(MeasureSpec.getSize(w),T.dp(context,154f)) }
    override fun onDraw(c:Canvas) {
        val scale=width/360f;val save=c.save();c.scale(scale,scale)
        paint.typeface=Typeface.create("sans-serif-light",Typeface.NORMAL)
        paint.color=T.TEXT2;paint.textSize=11f;paint.style=Paint.Style.FILL
        c.drawText(context.getString(R.string.instrument_local_surface),0f,22f,paint)
        paint.color=T.TEXT;paint.textSize=30f
        c.drawText(context.getString(R.string.instrument_title),0f,59f,paint)
        paint.textSize=30f;c.drawText("↗",328f,55f,paint)
        for(i in 0..3) {
            val x=14f+i*86;val y=101f
            paint.color=T.accent(i);paint.style=Paint.Style.STROKE;paint.strokeWidth=1.5f
            path.reset();path.moveTo(x,y);path.cubicTo(x+14,y-34,x+27,y+34,x+42,y);path.lineTo(x+65,y)
            c.drawPath(path,paint)
            c.drawCircle(x,y,3f,paint)
        }
        paint.color=T.TEXT3;paint.strokeWidth=1f;c.drawLine(0f,130f,360f,130f,paint)
        c.restoreToCount(save)
    }
}
