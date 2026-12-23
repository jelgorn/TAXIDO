package eu.taxido.customer.core.ui.design

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import eu.taxido.customer.R

val TaxidoFontFamily = FontFamily(
    Font(R.font.lato_regular, FontWeight.Normal),
    Font(R.font.lato_bold, FontWeight.Bold),
)

object TaxidoType {
    val body = TextStyle(fontFamily = TaxidoFontFamily, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 24.sp)
    val supporting = TextStyle(fontFamily = TaxidoFontFamily, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 20.sp)
    val pageHeading = TextStyle(fontFamily = TaxidoFontFamily, fontWeight = FontWeight.Bold,
        fontSize = 28.sp, lineHeight = 34.sp)
    val price = pageHeading
    val stepHeading = TextStyle(fontFamily = TaxidoFontFamily, fontWeight = FontWeight.Bold,
        fontSize = 24.sp, lineHeight = 30.sp)
    val button = TextStyle(fontFamily = TaxidoFontFamily, fontWeight = FontWeight.Bold,
        fontSize = 17.sp, lineHeight = 22.sp)
    val sectionHeading = TextStyle(fontFamily = TaxidoFontFamily, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, lineHeight = 28.sp)
}

val TaxidoTypography = Typography(
    displayLarge = TaxidoType.price,
    displayMedium = TaxidoType.price,
    displaySmall = TaxidoType.price,
    headlineLarge = TaxidoType.stepHeading,
    headlineMedium = TaxidoType.stepHeading,
    headlineSmall = TaxidoType.stepHeading,
    titleLarge = TaxidoType.stepHeading,
    titleMedium = TaxidoType.sectionHeading,
    titleSmall = TaxidoType.sectionHeading,
    bodyLarge = TaxidoType.body,
    bodyMedium = TaxidoType.body,
    bodySmall = TaxidoType.supporting,
    labelLarge = TaxidoType.button,
    labelMedium = TaxidoType.button,
    labelSmall = TaxidoType.button,
)
