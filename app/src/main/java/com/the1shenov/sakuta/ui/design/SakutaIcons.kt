package com.the1shenov.sakuta.ui.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Minimalist iOS-style monochrome vector icon kit (24dp viewport, 1.8dp crisp stroke).
 * Zero external icon library bloat, guaranteed consistent visual weight everywhere.
 */
object SakutaIcons {
    private val strokeBrush = SolidColor(Color.Black)

    private inline fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    private fun ImageVector.Builder.strokePath(pathData: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.85f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = pathData,
        )
    }

    val House: ImageVector by lazy {
        icon("House") {
            strokePath {
                moveTo(3.5f, 10.5f)
                lineTo(12f, 3.5f)
                lineTo(20.5f, 10.5f)
                moveTo(5.5f, 9.5f)
                verticalLineTo(19.5f)
                arcTo(1.5f, 1.5f, 0f, false, false, 7f, 21f)
                horizontalLineTo(17f)
                arcTo(1.5f, 1.5f, 0f, false, false, 18.5f, 19.5f)
                verticalLineTo(9.5f)
                moveTo(9.5f, 21f)
                verticalLineTo(15f)
                arcTo(1f, 1f, 0f, false, true, 10.5f, 14f)
                horizontalLineTo(13.5f)
                arcTo(1f, 1f, 0f, false, true, 14.5f, 15f)
                verticalLineTo(21f)
            }
        }
    }

    val History: ImageVector by lazy {
        icon("History") {
            strokePath {
                moveTo(3.5f, 12f)
                arcTo(8.5f, 8.5f, 0f, true, false, 6f, 6f)
                moveTo(3.5f, 4.5f)
                verticalLineTo(8.5f)
                horizontalLineTo(7.5f)
                moveTo(12f, 7.5f)
                verticalLineTo(12.2f)
                lineTo(15.2f, 14f)
            }
        }
    }

    val Plus: ImageVector by lazy {
        icon("Plus") {
            strokePath {
                moveTo(12f, 5f)
                verticalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(19f)
            }
        }
    }

    val Wallet: ImageVector by lazy {
        icon("Wallet") {
            strokePath {
                moveTo(4f, 7f)
                arcTo(2f, 2f, 0f, false, true, 6f, 5f)
                horizontalLineTo(18f)
                arcTo(2f, 2f, 0f, false, true, 20f, 7f)
                verticalLineTo(17f)
                arcTo(2f, 2f, 0f, false, true, 18f, 19f)
                horizontalLineTo(6f)
                arcTo(2f, 2f, 0f, false, true, 4f, 17f)
                close()
                moveTo(15f, 12f)
                horizontalLineTo(20f)
                moveTo(15.5f, 12f)
                arcTo(1f, 1f, 0f, true, false, 15.5f, 12.01f)
            }
        }
    }

    val Chart: ImageVector by lazy {
        icon("Chart") {
            strokePath {
                moveTo(5f, 19f)
                verticalLineTo(13f)
                moveTo(10f, 19f)
                verticalLineTo(6f)
                moveTo(15f, 19f)
                verticalLineTo(10f)
                moveTo(20f, 19f)
                verticalLineTo(8f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        icon("Settings") {
            strokePath {
                moveTo(12f, 15f)
                arcTo(3f, 3f, 0f, true, false, 12f, 9f)
                arcTo(3f, 3f, 0f, true, false, 12f, 15f)
                moveTo(12f, 3.5f)
                verticalLineTo(5.5f)
                moveTo(12f, 18.5f)
                verticalLineTo(20.5f)
                moveTo(3.5f, 12f)
                horizontalLineTo(5.5f)
                moveTo(18.5f, 12f)
                horizontalLineTo(20.5f)
                moveTo(5.9f, 5.9f)
                lineTo(7.4f, 7.4f)
                moveTo(16.6f, 16.6f)
                lineTo(18.1f, 18.1f)
                moveTo(18.1f, 5.9f)
                lineTo(16.6f, 7.4f)
                moveTo(7.4f, 16.6f)
                lineTo(5.9f, 18.1f)
            }
        }
    }

    val BackArrow: ImageVector by lazy {
        icon("BackArrow") {
            strokePath {
                moveTo(15f, 5f)
                lineTo(8f, 12f)
                lineTo(15f, 19f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            strokePath {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val EyeOpen: ImageVector by lazy {
        icon("EyeOpen") {
            strokePath {
                moveTo(2.5f, 12f)
                curveTo(5f, 7.5f, 8.5f, 6f, 12f, 6f)
                curveTo(15.5f, 6f, 19f, 7.5f, 21.5f, 12f)
                curveTo(19f, 16.5f, 15.5f, 18f, 12f, 18f)
                curveTo(8.5f, 18f, 5f, 16.5f, 2.5f, 12f)
                close()
                moveTo(12f, 14.5f)
                arcTo(2.5f, 2.5f, 0f, true, false, 12f, 9.5f)
                arcTo(2.5f, 2.5f, 0f, true, false, 12f, 14.5f)
            }
        }
    }

    val EyeClosed: ImageVector by lazy {
        icon("EyeClosed") {
            strokePath {
                moveTo(3f, 3f)
                lineTo(21f, 21f)
                moveTo(10.5f, 6.2f)
                curveTo(11f, 6.1f, 11.5f, 6f, 12f, 6f)
                curveTo(15.5f, 6f, 19f, 7.5f, 21.5f, 12f)
                curveTo(20.6f, 13.7f, 19.4f, 15f, 18f, 16f)
                moveTo(6f, 8f)
                curveTo(4.6f, 9f, 3.4f, 10.3f, 2.5f, 12f)
                curveTo(5f, 16.5f, 8.5f, 18f, 12f, 18f)
                curveTo(13.3f, 18f, 14.6f, 17.7f, 15.8f, 17.2f)
            }
        }
    }

    val Transfer: ImageVector by lazy {
        icon("Transfer") {
            strokePath {
                moveTo(7f, 8f)
                horizontalLineTo(18f)
                moveTo(14.5f, 4.5f)
                lineTo(18f, 8f)
                lineTo(14.5f, 11.5f)
                moveTo(17f, 16f)
                horizontalLineTo(6f)
                moveTo(9.5f, 12.5f)
                lineTo(6f, 16f)
                lineTo(9.5f, 19.5f)
            }
        }
    }

    val ExpenseArrow: ImageVector by lazy {
        icon("ExpenseArrow") {
            strokePath {
                moveTo(7f, 17f)
                lineTo(17f, 7f)
                moveTo(9f, 7f)
                horizontalLineTo(17f)
                verticalLineTo(15f)
            }
        }
    }

    val IncomeArrow: ImageVector by lazy {
        icon("IncomeArrow") {
            strokePath {
                moveTo(17f, 7f)
                lineTo(7f, 17f)
                moveTo(15f, 17f)
                horizontalLineTo(7f)
                verticalLineTo(9f)
            }
        }
    }

    val Refund: ImageVector by lazy {
        icon("Refund") {
            strokePath {
                moveTo(9f, 7f)
                lineTo(5f, 11f)
                lineTo(9f, 15f)
                moveTo(5.5f, 11f)
                horizontalLineTo(14f)
                arcTo(4.5f, 4.5f, 0f, true, true, 14f, 20f)
                horizontalLineTo(11f)
            }
        }
    }

    val Search: ImageVector by lazy {
        icon("Search") {
            strokePath {
                moveTo(11f, 18f)
                arcTo(7f, 7f, 0f, true, false, 11f, 4f)
                arcTo(7f, 7f, 0f, true, false, 11f, 18f)
                moveTo(16.2f, 16.2f)
                lineTo(20.5f, 20.5f)
            }
        }
    }

    val Sliders: ImageVector by lazy {
        icon("Sliders") {
            strokePath {
                moveTo(4f, 7f)
                horizontalLineTo(20f)
                moveTo(4f, 12f)
                horizontalLineTo(20f)
                moveTo(4f, 17f)
                horizontalLineTo(20f)
                moveTo(9f, 5f)
                verticalLineTo(9f)
                moveTo(15f, 10f)
                verticalLineTo(14f)
                moveTo(11f, 15f)
                verticalLineTo(19f)
            }
        }
    }

    val MoreHorizontal: ImageVector by lazy {
        icon("MoreHorizontal") {
            strokePath {
                moveTo(6f, 12f)
                horizontalLineTo(6.05f)
                moveTo(12f, 12f)
                horizontalLineTo(12.05f)
                moveTo(18f, 12f)
                horizontalLineTo(18.05f)
            }
        }
    }

    val ChevronLeft: ImageVector by lazy {
        icon("ChevronLeft") {
            strokePath {
                moveTo(14.5f, 6.5f)
                lineTo(9f, 12f)
                lineTo(14.5f, 17.5f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            strokePath {
                moveTo(9.5f, 6.5f)
                lineTo(15f, 12f)
                lineTo(9.5f, 17.5f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            strokePath {
                moveTo(6.5f, 9.5f)
                lineTo(12f, 15f)
                lineTo(17.5f, 9.5f)
            }
        }
    }

    val ArrowRight: ImageVector by lazy {
        icon("ArrowRight") {
            strokePath {
                moveTo(5f, 12f)
                horizontalLineTo(19f)
                moveTo(13.5f, 6.5f)
                lineTo(19f, 12f)
                lineTo(13.5f, 17.5f)
            }
        }
    }

    val DragHandle: ImageVector by lazy {
        icon("DragHandle") {
            strokePath {
                moveTo(6f, 9f)
                horizontalLineTo(18f)
                moveTo(6f, 15f)
                horizontalLineTo(18f)
            }
        }
    }

    val Backspace: ImageVector by lazy {
        icon("Backspace") {
            strokePath {
                moveTo(9.5f, 6f)
                horizontalLineTo(19f)
                arcTo(1.5f, 1.5f, 0f, false, true, 20.5f, 7.5f)
                verticalLineTo(16.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 19f, 18f)
                horizontalLineTo(9.5f)
                lineTo(4f, 12f)
                close()
                moveTo(12.5f, 9.5f)
                lineTo(16.5f, 14.5f)
                moveTo(16.5f, 9.5f)
                lineTo(12.5f, 14.5f)
            }
        }
    }

    val Bank: ImageVector by lazy {
        icon("Bank") {
            strokePath {
                moveTo(3.5f, 9.5f)
                lineTo(12f, 4.5f)
                lineTo(20.5f, 9.5f)
                close()
                moveTo(6f, 10f)
                verticalLineTo(18f)
                moveTo(10f, 10f)
                verticalLineTo(18f)
                moveTo(14f, 10f)
                verticalLineTo(18f)
                moveTo(18f, 10f)
                verticalLineTo(18f)
                moveTo(3.5f, 19.5f)
                horizontalLineTo(20.5f)
            }
        }
    }

    val Cash: ImageVector by lazy {
        icon("Cash") {
            strokePath {
                moveTo(3.5f, 7.5f)
                horizontalLineTo(20.5f)
                verticalLineTo(16.5f)
                horizontalLineTo(3.5f)
                close()
                moveTo(12f, 14.2f)
                arcTo(2.2f, 2.2f, 0f, true, false, 12f, 9.8f)
                arcTo(2.2f, 2.2f, 0f, true, false, 12f, 14.2f)
            }
        }
    }

    val Card: ImageVector by lazy {
        icon("Card") {
            strokePath {
                moveTo(3.5f, 6.5f)
                horizontalLineTo(20.5f)
                verticalLineTo(17.5f)
                horizontalLineTo(3.5f)
                close()
                moveTo(3.5f, 10f)
                horizontalLineTo(20.5f)
                moveTo(7f, 14.5f)
                horizontalLineTo(11f)
            }
        }
    }

    val Shield: ImageVector by lazy {
        icon("Shield") {
            strokePath {
                moveTo(12f, 3.5f)
                lineTo(19f, 6.5f)
                verticalLineTo(11.8f)
                curveTo(19f, 16.2f, 16f, 19.3f, 12f, 20.8f)
                curveTo(8f, 19.3f, 5f, 16.2f, 5f, 11.8f)
                verticalLineTo(6.5f)
                close()
                moveTo(9.5f, 12.2f)
                lineTo(11.2f, 13.9f)
                lineTo(14.8f, 10.3f)
            }
        }
    }

    val Upload: ImageVector by lazy {
        icon("Upload") {
            strokePath {
                moveTo(12f, 15.5f)
                verticalLineTo(5f)
                moveTo(8f, 8.5f)
                lineTo(12f, 4.5f)
                lineTo(16f, 8.5f)
                moveTo(4.5f, 14.5f)
                verticalLineTo(18f)
                arcTo(1.5f, 1.5f, 0f, false, false, 6f, 19.5f)
                horizontalLineTo(18f)
                arcTo(1.5f, 1.5f, 0f, false, false, 19.5f, 18f)
                verticalLineTo(14.5f)
            }
        }
    }

    val Download: ImageVector by lazy {
        icon("Download") {
            strokePath {
                moveTo(12f, 4.5f)
                verticalLineTo(15f)
                moveTo(8f, 11.5f)
                lineTo(12f, 15.5f)
                lineTo(16f, 11.5f)
                moveTo(4.5f, 14.5f)
                verticalLineTo(18f)
                arcTo(1.5f, 1.5f, 0f, false, false, 6f, 19.5f)
                horizontalLineTo(18f)
                arcTo(1.5f, 1.5f, 0f, false, false, 19.5f, 18f)
                verticalLineTo(14.5f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            strokePath {
                moveTo(6.5f, 11f)
                horizontalLineTo(17.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 19f, 12.5f)
                verticalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 17.5f, 20f)
                horizontalLineTo(6.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 5f, 18.5f)
                verticalLineTo(12.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 6.5f, 11f)
                close()
                moveTo(8.5f, 11f)
                verticalLineTo(8f)
                arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f)
                verticalLineTo(11f)
            }
        }
    }

    val FileArchive: ImageVector by lazy {
        icon("FileArchive") {
            strokePath {
                moveTo(6.5f, 3.5f)
                horizontalLineTo(14f)
                lineTo(18.5f, 8f)
                verticalLineTo(19f)
                arcTo(1.5f, 1.5f, 0f, false, true, 17f, 20.5f)
                horizontalLineTo(6.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 5f, 19f)
                verticalLineTo(5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 6.5f, 3.5f)
                close()
                moveTo(13.5f, 3.5f)
                verticalLineTo(8.5f)
                horizontalLineTo(18.5f)
                moveTo(9f, 13f)
                horizontalLineTo(15f)
                moveTo(9f, 16.5f)
                horizontalLineTo(13f)
            }
        }
    }

    val Clipboard: ImageVector by lazy {
        icon("Clipboard") {
            strokePath {
                moveTo(9f, 5f)
                horizontalLineTo(7f)
                arcTo(1.5f, 1.5f, 0f, false, false, 5.5f, 6.5f)
                verticalLineTo(19f)
                arcTo(1.5f, 1.5f, 0f, false, false, 7f, 20.5f)
                horizontalLineTo(17f)
                arcTo(1.5f, 1.5f, 0f, false, false, 18.5f, 19f)
                verticalLineTo(6.5f)
                arcTo(1.5f, 1.5f, 0f, false, false, 17f, 5f)
                horizontalLineTo(15f)
                moveTo(9.5f, 3.5f)
                horizontalLineTo(14.5f)
                arcTo(1f, 1f, 0f, false, true, 15.5f, 4.5f)
                verticalLineTo(6f)
                arcTo(1f, 1f, 0f, false, true, 14.5f, 7f)
                horizontalLineTo(9.5f)
                arcTo(1f, 1f, 0f, false, true, 8.5f, 6f)
                verticalLineTo(4.5f)
                arcTo(1f, 1f, 0f, false, true, 9.5f, 3.5f)
                close()
            }
        }
    }

    val CategoryGrid: ImageVector by lazy {
        icon("CategoryGrid") {
            strokePath {
                moveTo(4.5f, 5.5f)
                arcTo(1f, 1f, 0f, false, true, 5.5f, 4.5f)
                horizontalLineTo(9.5f)
                arcTo(1f, 1f, 0f, false, true, 10.5f, 5.5f)
                verticalLineTo(9.5f)
                arcTo(1f, 1f, 0f, false, true, 9.5f, 10.5f)
                horizontalLineTo(5.5f)
                arcTo(1f, 1f, 0f, false, true, 4.5f, 9.5f)
                close()
                moveTo(13.5f, 5.5f)
                arcTo(1f, 1f, 0f, false, true, 14.5f, 4.5f)
                horizontalLineTo(18.5f)
                arcTo(1f, 1f, 0f, false, true, 19.5f, 5.5f)
                verticalLineTo(9.5f)
                arcTo(1f, 1f, 0f, false, true, 18.5f, 10.5f)
                horizontalLineTo(14.5f)
                arcTo(1f, 1f, 0f, false, true, 13.5f, 9.5f)
                close()
                moveTo(4.5f, 14.5f)
                arcTo(1f, 1f, 0f, false, true, 5.5f, 13.5f)
                horizontalLineTo(9.5f)
                arcTo(1f, 1f, 0f, false, true, 10.5f, 14.5f)
                verticalLineTo(18.5f)
                arcTo(1f, 1f, 0f, false, true, 9.5f, 19.5f)
                horizontalLineTo(5.5f)
                arcTo(1f, 1f, 0f, false, true, 4.5f, 18.5f)
                close()
                moveTo(13.5f, 14.5f)
                arcTo(1f, 1f, 0f, false, true, 14.5f, 13.5f)
                horizontalLineTo(18.5f)
                arcTo(1f, 1f, 0f, false, true, 19.5f, 14.5f)
                verticalLineTo(18.5f)
                arcTo(1f, 1f, 0f, false, true, 18.5f, 19.5f)
                horizontalLineTo(14.5f)
                arcTo(1f, 1f, 0f, false, true, 13.5f, 18.5f)
                close()
            }
        }
    }

    val Calendar: ImageVector by lazy {
        icon("Calendar") {
            strokePath {
                moveTo(4.5f, 7.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 6f, 6f)
                horizontalLineTo(18f)
                arcTo(1.5f, 1.5f, 0f, false, true, 19.5f, 7.5f)
                verticalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 18f, 20f)
                horizontalLineTo(6f)
                arcTo(1.5f, 1.5f, 0f, false, true, 4.5f, 18.5f)
                close()
                moveTo(8f, 4f)
                verticalLineTo(7f)
                moveTo(16f, 4f)
                verticalLineTo(7f)
                moveTo(4.5f, 10.5f)
                horizontalLineTo(19.5f)
                for (y in listOf(13.5f, 16.5f)) {
                    for (x in listOf(8.5f, 12f, 15.5f)) {
                        moveTo(x, y)
                        lineTo(x + 0.1f, y)
                    }
                }
            }
        }
    }

    val Comment: ImageVector by lazy {
        icon("Comment") {
            strokePath {
                moveTo(5.5f, 5.5f)
                horizontalLineTo(18.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 20f, 7f)
                verticalLineTo(15f)
                arcTo(1.5f, 1.5f, 0f, false, true, 18.5f, 16.5f)
                horizontalLineTo(10f)
                lineTo(6f, 19.5f)
                verticalLineTo(16.5f)
                horizontalLineTo(5.5f)
                arcTo(1.5f, 1.5f, 0f, false, true, 4f, 15f)
                verticalLineTo(7f)
                arcTo(1.5f, 1.5f, 0f, false, true, 5.5f, 5.5f)
                close()
                for (x in listOf(8.5f, 12f, 15.5f)) {
                    moveTo(x, 11f)
                    lineTo(x + 0.1f, 11f)
                }
            }
        }
    }

    val Check: ImageVector by lazy {
        icon("Check") {
            strokePath {
                moveTo(5f, 12.5f)
                lineTo(9.8f, 17.2f)
                lineTo(19f, 7.5f)
            }
        }
    }
}
