package fyi.morsel.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.tooling.preview.PreviewWrapperProvider

/**
 * Wraps Compose previews in [MorselTheme] with static editorial colors (`dynamicColor = false`)
 * so previews render deterministically across light and dark configurations.
 */
class MorselPreviewWrapper : PreviewWrapperProvider {
    @Composable
    override fun Wrap(content: @Composable () -> Unit) {
        MorselTheme(dynamicColor = false, content = content)
    }
}

/**
 * Multi-preview annotation rendering both Light and Dark themes inside [MorselPreviewWrapper].
 */
@PreviewLightDark
@PreviewWrapper(wrapper = MorselPreviewWrapper::class)
annotation class MorselPreviewLightDark

/**
 * Single-theme preview annotation rendering inside [MorselPreviewWrapper].
 */
@Preview
@PreviewWrapper(wrapper = MorselPreviewWrapper::class)
annotation class MorselPreview
