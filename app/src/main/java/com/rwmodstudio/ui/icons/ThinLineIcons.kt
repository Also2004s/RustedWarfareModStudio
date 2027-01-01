package com.rwmodstudio.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 超细线条自定义矢量图标（24×24 栅格，0.8 描边，圆头圆角）。
 * 颜色由 Icon 的 tint 统一着色。
 */
object ThinLineIcons {
    private const val STROKE_WIDTH = 0.8f

    /** 查重：单个放大镜 */
    val Magnifier: ImageVector by lazy {
        ImageVector.Builder(
            name = "ThinMagnifier",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            strokePath {
                // 镜片圆环
                moveTo(10.5f, 4f)
                curveTo(14.09f, 4f, 17f, 6.91f, 17f, 10.5f)
                curveTo(17f, 14.09f, 14.09f, 17f, 10.5f, 17f)
                curveTo(6.91f, 17f, 4f, 14.09f, 4f, 10.5f)
                curveTo(4f, 6.91f, 6.91f, 4f, 10.5f, 4f)
                close()
                // 镜柄
                moveTo(15.1f, 15.1f)
                lineTo(21f, 21f)
            }
        }.build()
    }

    /** INI 配置文件：左侧竖线开口的文档 + 从缺口挤出的 <> */
    val DocumentCode: ImageVector by lazy {
        ImageVector.Builder(
            name = "ThinDocumentCode",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            strokePath {
                // 文档外框（右上折角；左侧竖线中段留更大的开口）
                moveTo(6.5f, 13.2f)
                lineTo(6.5f, 2.5f)
                lineTo(13.5f, 2.5f)
                lineTo(18.5f, 7.5f)
                lineTo(18.5f, 21.5f)
                lineTo(6.5f, 21.5f)
                lineTo(6.5f, 20.2f)
                // 折角
                moveTo(13.5f, 2.5f)
                lineTo(13.5f, 7.5f)
                lineTo(18.5f, 7.5f)
                // 左尖括号 <：从左侧开口探出去
                moveTo(5.3f, 14.8f)
                lineTo(2f, 17f)
                lineTo(5.3f, 19.2f)
                // 右尖括号 >：留在文档内
                moveTo(7.7f, 14.8f)
                lineTo(11f, 17f)
                lineTo(7.7f, 19.2f)
            }
        }.build()
    }

    private fun ImageVector.Builder.strokePath(block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = STROKE_WIDTH,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block
        )
    }
}
