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

    /** 通用文件：折角文档 */
    val File: ImageVector by lazy {
        builder("ThinFile").apply {
            strokePath {
                moveTo(6.5f, 2.5f)
                lineTo(13.5f, 2.5f)
                lineTo(18.5f, 7.5f)
                lineTo(18.5f, 21.5f)
                lineTo(6.5f, 21.5f)
                close()
                moveTo(13.5f, 2.5f)
                lineTo(13.5f, 7.5f)
                lineTo(18.5f, 7.5f)
            }
        }.build()
    }

    /** 文件夹 */
    val Folder: ImageVector by lazy {
        builder("ThinFolder").apply {
            strokePath {
                moveTo(3f, 18.5f)
                lineTo(3f, 6.5f)
                curveTo(3f, 5.6333f, 3.4333f, 5.2f, 4.3f, 5.2f)
                lineTo(8.8f, 5.2f)
                curveTo(9.2f, 5.2f, 9.5667f, 5.3667f, 9.9f, 5.7f)
                lineTo(11.2f, 7.2f)
                lineTo(19.5f, 7.2f)
                curveTo(20.5f, 7.2f, 21f, 7.7f, 21f, 8.7f)
                lineTo(21f, 18.5f)
                curveTo(21f, 19.3667f, 20.5667f, 19.8f, 19.7f, 19.8f)
                lineTo(4.3f, 19.8f)
                curveTo(3.4333f, 19.8f, 3f, 19.3667f, 3f, 18.5f)
                close()
            }
        }.build()
    }

    /** 模组包：封口盒子 */
    val Package: ImageVector by lazy {
        builder("ThinPackage").apply {
            strokePath {
                moveTo(4f, 8.2f)
                lineTo(12f, 4f)
                lineTo(20f, 8.2f)
                lineTo(20f, 16.2f)
                lineTo(12f, 20.4f)
                lineTo(4f, 16.2f)
                close()
                moveTo(4f, 8.2f)
                lineTo(12f, 12.4f)
                lineTo(20f, 8.2f)
                moveTo(12f, 12.4f)
                lineTo(12f, 20.4f)
            }
        }.build()
    }

    /** 分享：向上导出 */
    val Share: ImageVector by lazy {
        builder("ThinShare").apply {
            strokePath {
                moveTo(12f, 15f)
                lineTo(12f, 3.5f)
                moveTo(8.2f, 7.3f)
                lineTo(12f, 3.5f)
                lineTo(15.8f, 7.3f)
                moveTo(5f, 13f)
                lineTo(5f, 19.5f)
                lineTo(19f, 19.5f)
                lineTo(19f, 13f)
            }
        }.build()
    }

    /** 打包：向下装入 */
    val Pack: ImageVector by lazy {
        builder("ThinPack").apply {
            strokePath {
                moveTo(12f, 3.5f)
                lineTo(12f, 15.5f)
                moveTo(8.2f, 11.7f)
                lineTo(12f, 15.5f)
                lineTo(15.8f, 11.7f)
                moveTo(5f, 15f)
                lineTo(5f, 19.5f)
                lineTo(19f, 19.5f)
                lineTo(19f, 15f)
            }
        }.build()
    }

    /** 置顶书签 */
    val Bookmark: ImageVector by lazy {
        builder("ThinBookmark").apply {
            strokePath {
                moveTo(7f, 4f)
                lineTo(17f, 4f)
                lineTo(17f, 20f)
                lineTo(12f, 16.2f)
                lineTo(7f, 20f)
                close()
            }
        }.build()
    }

    /** 删除 */
    val Trash: ImageVector by lazy {
        builder("ThinTrash").apply {
            strokePath {
                moveTo(5f, 7f)
                lineTo(19f, 7f)
                moveTo(9.5f, 7f)
                lineTo(9.5f, 5f)
                lineTo(14.5f, 5f)
                lineTo(14.5f, 7f)
                moveTo(7f, 7f)
                lineTo(8f, 19.5f)
                lineTo(16f, 19.5f)
                lineTo(17f, 7f)
                moveTo(10.2f, 10.5f)
                lineTo(10.5f, 16.5f)
                moveTo(13.8f, 10.5f)
                lineTo(13.5f, 16.5f)
            }
        }.build()
    }

    /** 差异对比 */
    val Compare: ImageVector by lazy {
        builder("ThinCompare").apply {
            strokePath {
                moveTo(4f, 8f)
                lineTo(15f, 8f)
                moveTo(11.2f, 4.2f)
                lineTo(15f, 8f)
                lineTo(11.2f, 11.8f)
                moveTo(20f, 16f)
                lineTo(9f, 16f)
                moveTo(12.8f, 12.2f)
                lineTo(9f, 16f)
                lineTo(12.8f, 19.8f)
            }
        }.build()
    }

    /** 最近记录 */
    val History: ImageVector by lazy {
        builder("ThinHistory").apply {
            strokePath {
                moveTo(4.5f, 12f)
                curveTo(4.5f, 7.8f, 7.8f, 4.5f, 12f, 4.5f)
                curveTo(16.2f, 4.5f, 19.5f, 7.8f, 19.5f, 12f)
                curveTo(19.5f, 16.2f, 16.2f, 19.5f, 12f, 19.5f)
                curveTo(8.7f, 19.5f, 5.9f, 17.5f, 4.8f, 14.7f)
                moveTo(4.5f, 19f)
                lineTo(4.5f, 13f)
                lineTo(10.5f, 13f)
                moveTo(12f, 8.5f)
                lineTo(12f, 12.5f)
                lineTo(15f, 14.2f)
            }
        }.build()
    }

    /** 刷新 */
    val Refresh: ImageVector by lazy {
        builder("ThinRefresh").apply {
            strokePath {
                moveTo(20f, 11f)
                curveTo(19.5f, 6.8f, 16f, 3.8f, 12f, 3.8f)
                curveTo(8f, 3.8f, 4.6f, 6.6f, 4f, 10.5f)
                moveTo(20f, 5f)
                lineTo(20f, 11f)
                lineTo(14f, 11f)
                moveTo(4f, 13f)
                curveTo(4.5f, 17.2f, 8f, 20.2f, 12f, 20.2f)
                curveTo(16f, 20.2f, 19.4f, 17.4f, 20f, 13.5f)
                moveTo(4f, 19f)
                lineTo(4f, 13f)
                lineTo(10f, 13f)
            }
        }.build()
    }

    /** 三横线菜单 */
    val Menu: ImageVector by lazy {
        builder("ThinMenu").apply {
            strokePath {
                moveTo(4f, 7f)
                lineTo(20f, 7f)
                moveTo(4f, 12f)
                lineTo(20f, 12f)
                moveTo(4f, 17f)
                lineTo(20f, 17f)
            }
        }.build()
    }

    private fun builder(name: String): ImageVector.Builder =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )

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
