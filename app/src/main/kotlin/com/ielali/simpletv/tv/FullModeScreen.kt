package com.ielali.simpletv.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ielali.simpletv.R

/**
 * Full mode until its screens arrive (M3 slices 3 to 5): what the TV is in and how to go back. Nothing
 * plays and no key is Telly's; BACK leaves for Google TV's home, as an ordinary app does (F5).
 */
@Composable
fun FullModeScreen(configUrl: String?) {
    Column(
        Modifier.fillMaxSize().background(Color(0xFF0B1220)).padding(48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.full_soon_title), color = Color(0xFFF2F4F8), fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text(
            stringResource(R.string.full_soon_body), color = Color(0xFFAAB4C6), fontSize = 22.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 24.dp).widthIn(max = 720.dp),
        )
        // An address reads left to right in every language. Without one, the TV is not on the network,
        // said in the TV's language and direction.
        Text(
            configUrl ?: stringResource(R.string.full_no_network), color = Color(0xFFF2F4F8), fontSize = 28.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            style = if (configUrl != null) TextStyle(textDirection = TextDirection.Ltr) else TextStyle.Default,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}
