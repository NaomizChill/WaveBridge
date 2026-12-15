package com.ilya.tvstream.receiver.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Icon
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.ilya.tvstream.receiver.R

internal fun encodeQrImageBitmap(
    content: String,
    sizePx: Int = 360
): ImageBitmap? {
    if (content.isBlank() || sizePx <= 0) return null
    return runCatching {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }.asImageBitmap()
    }.getOrNull()
}

private data class TvDonationMethod(
    val labelRes: Int,
    val payload: String,
    val tag: String
)

private val TV_DONATION_METHODS = listOf(
    TvDonationMethod(
        labelRes = R.string.tv_support_boosty,
        payload = "https://boosty.to/naomizchill/donate",
        tag = "tv_donation_opt_boosty"
    ),
    TvDonationMethod(
        labelRes = R.string.tv_support_usdt_ton,
        payload = "UQAyh3wO7iAn1MkhcXERYfufDBTmdss7FQ5csYd5eaLbsLo8",
        tag = "tv_donation_opt_ton"
    ),
    TvDonationMethod(
        labelRes = R.string.tv_support_usdt_trc20,
        payload = "TDdLtWSE21d9GDFJxrbos5vo1cLZdHSZYi",
        tag = "tv_donation_opt_trc20"
    ),
    TvDonationMethod(
        labelRes = R.string.tv_support_evm,
        payload = "0xFe6107503800e2CdCa2f3f4353AF7B326E415A70",
        tag = "tv_donation_opt_evm"
    )
)

@Composable
fun TvQrConnectDialog(
    qrUri: String,
    endpointLabel: String,
    tvName: String,
    palette: TvExpressivePalette = TvExpressivePalette.Default,
    onClose: () -> Unit,
    backEnabled: Boolean = true
) {
    val closeFocusRequester = remember { FocusRequester() }
    val qrBitmap = remember(qrUri) { encodeQrImageBitmap(qrUri, sizePx = 420) }

    LaunchedEffect(backEnabled) {
        if (backEnabled) {
            runCatching { closeFocusRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(enabled = backEnabled, onDismiss = onClose)
            .background(Color.Black.copy(alpha = 0.80f))
            .padding(horizontal = 44.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .focusGroup()
                .testTag("tv_qr_connect_dialog")
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF171A1E))
                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(24.dp))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ProvideTextStyle(TvThemeTokens.Typography.labelLarge) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = null, tint = palette.accent, modifier = Modifier.size(24.dp))
                    Text(
                        text = stringResource(R.string.tv_qr_dialog_title),
                        color = Color(0xFFEDEFEA),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(204.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (qrBitmap != null) {
                            Image(
                                bitmap = qrBitmap,
                                contentDescription = stringResource(R.string.tv_qr_cd),
                                filterQuality = FilterQuality.None,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = tvName,
                            color = Color(0xFFEDEFEA),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = endpointLabel,
                            color = palette.accent,
                            fontSize = 17.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.tv_qr_dialog_hint),
                            color = Color(0xFFAEB6C0),
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Text(
                            text = qrUri,
                            color = Color(0xFF7E8791),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    ExpressiveFocusButton(
                        onClick = onClose,
                        isPrimary = true,
                        accent = palette.accent,
                        onAccent = palette.onAccent,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        modifier = Modifier
                            .focusRequester(closeFocusRequester)
                            .testTag("tv_qr_connect_close")
                    ) {
                        Text(stringResource(R.string.tv_drawer_close_back), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun TvDonationDialog(
    palette: TvExpressivePalette = TvExpressivePalette.Default,
    onClose: () -> Unit,
    backEnabled: Boolean = true
) {
    var selectedIdx by rememberSaveable { mutableIntStateOf(0) }
    val selected = TV_DONATION_METHODS.getOrElse(selectedIdx) { TV_DONATION_METHODS.first() }
    val qrBitmap = remember(selected.payload) { encodeQrImageBitmap(selected.payload, sizePx = 400) }
    val firstTabFocusRequester = remember { FocusRequester() }

    LaunchedEffect(backEnabled) {
        if (backEnabled) {
            runCatching { firstTabFocusRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(enabled = backEnabled, onDismiss = onClose)
            .background(Color.Black.copy(alpha = 0.80f))
            .padding(horizontal = 44.dp, vertical = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .focusGroup()
                .testTag("tv_donation_dialog")
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF171A1E))
                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(24.dp))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ProvideTextStyle(TvThemeTokens.Typography.labelLarge) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = stringResource(R.string.tv_support_dialog_title),
                            color = Color(0xFFEDEFEA),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ExpressiveFocusButton(
                        onClick = onClose,
                        isPrimary = false,
                        focusedScale = 1.03f,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("tv_donation_close")
                    ) {
                        Text(stringResource(R.string.tv_action_close), maxLines = 1, softWrap = false)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TV_DONATION_METHODS.forEachIndexed { idx, method ->
                        val isSelected = idx == selectedIdx
                        ExpressiveFocusButton(
                            onClick = { selectedIdx = idx },
                            isPrimary = isSelected,
                            accent = palette.accent,
                            onAccent = palette.onAccent,
                            cornerRadius = 14.dp,
                            focusedScale = 1.025f,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .let { base ->
                                    if (idx == 0) base.focusRequester(firstTabFocusRequester) else base
                                }
                                .testTag(method.tag)
                        ) {
                            Text(
                                text = stringResource(method.labelRes),
                                fontSize = 12.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(180.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (qrBitmap != null) {
                            Image(
                                bitmap = qrBitmap,
                                contentDescription = stringResource(selected.labelRes),
                                filterQuality = FilterQuality.None,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF20242A))
                            .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(16.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(selected.labelRes),
                            color = palette.accent,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.tv_support_dialog_note),
                            color = Color(0xFFAEB6C0),
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF14171B))
                                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = selected.payload,
                                color = Color(0xFFEDEFEA),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "TvDonationDialog", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun TvDonationDialogPreview() {
    WaveBridgeTvTheme {
        TvDonationDialog(
            palette = TvExpressivePalette.Default,
            onClose = {}
        )
    }
}
