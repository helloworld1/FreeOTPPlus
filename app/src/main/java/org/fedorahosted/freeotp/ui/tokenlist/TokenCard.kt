package org.fedorahosted.freeotp.ui.tokenlist

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.OtpToken
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.fedorahosted.freeotp.data.legacy.TokenCode
import org.fedorahosted.freeotp.ui.MainViewModel
import org.fedorahosted.freeotp.ui.components.OtpProgressBar
import org.fedorahosted.freeotp.ui.components.OtpProgressRing
import org.fedorahosted.freeotp.ui.components.TokenAvatar
import org.fedorahosted.freeotp.ui.components.UiTestTags
import org.fedorahosted.freeotp.ui.theme.FreeOtpTheme
import org.fedorahosted.freeotp.ui.theme.OtpCodeCompactHotpDenseTextStyle
import org.fedorahosted.freeotp.ui.theme.OtpCodeCompactHotpTextStyle
import org.fedorahosted.freeotp.ui.theme.OtpCodeCompactRowDenseTextStyle
import org.fedorahosted.freeotp.ui.theme.OtpCodeCompactRowTextStyle
import org.fedorahosted.freeotp.ui.theme.OtpCodeCompactTextStyle
import org.fedorahosted.freeotp.ui.theme.OtpCodeTextStyle
import org.fedorahosted.freeotp.util.ThemeMode
import org.fedorahosted.freeotp.util.TokenCardStyle
import org.fedorahosted.freeotp.util.TokenCodeGrouping
import org.fedorahosted.freeotp.util.TokenRevealMode
import org.fedorahosted.freeotp.util.TokenTimerStyle

private const val DEFAULT_HOTP_COOLDOWN_MS = 5_000L
internal val TokenCardShape = RoundedCornerShape(16.dp)
internal val CompactTokenCardShape = RoundedCornerShape(12.dp)

internal fun tokenCardShape(style: TokenCardStyle): RoundedCornerShape {
    return if (style == TokenCardStyle.COMPACT) CompactTokenCardShape else TokenCardShape
}

object TokenCardConfig {
    @VisibleForTesting
    @Volatile
    var hotpCooldownMsOverride: Long? = null

    fun effectiveHotpCooldownMs(): Long = hotpCooldownMsOverride ?: DEFAULT_HOTP_COOLDOWN_MS
}

@Composable
fun TokenCard(
    token: OtpToken,
    activeEntry: MainViewModel.ActiveTokenCodeEntry?,
    imageRefreshVersion: Long,
    isDragging: Boolean,
    onCardClick: (OtpToken) -> Unit,
    onCodeExpired: (Long) -> Unit,
    onEdit: (OtpToken) -> Unit,
    onDelete: (OtpToken) -> Unit,
    onShareToOtherApps: (OtpToken) -> Unit,
    onShareQrCode: (OtpToken) -> Unit,
    modifier: Modifier = Modifier,
    tokenTimerStyle: TokenTimerStyle = TokenTimerStyle.CIRCLE,
    tokenCardStyle: TokenCardStyle = TokenCardStyle.STANDARD,
    tokenRevealMode: TokenRevealMode = TokenRevealMode.TAP_TO_REVEAL,
    tokenCodeGrouping: TokenCodeGrouping = TokenCodeGrouping.TWO_GROUPS,
    allowCopyWhenRevealed: Boolean = true,
    liveClockMillisProvider: () -> Long = { 0L },
    onResolveLiveTotpCode: (OtpToken) -> TokenCode? = { null },
    onAdvanceHotp: (OtpToken) -> Unit = onCardClick,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val placeholder = remember(token.digits, tokenCodeGrouping) {
        TokenDisplayUtil.buildPlaceholder(token.digits, tokenCodeGrouping)
    }

    val isAlwaysRevealTotp = tokenRevealMode == TokenRevealMode.ALWAYS_REVEAL &&
        token.tokenType == OtpTokenType.TOTP

    var rawDisplayedCode by remember(token.id) { mutableStateOf<String?>(null) }
    var currentProgress by remember(token.id) { mutableIntStateOf(0) }
    var totalProgress by remember(token.id) { mutableIntStateOf(0) }
    var isHotpAdvanceEnabled by remember(token.id) { mutableStateOf(true) }
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(token.id, activeEntry?.generation, activeEntry?.code, isAlwaysRevealTotp, lifecycleOwner) {
        if (isAlwaysRevealTotp) {
            rawDisplayedCode = null
            currentProgress = 0
            totalProgress = 0
            isHotpAdvanceEnabled = true
            return@LaunchedEffect
        }
        val codes = activeEntry?.code
        if (codes == null) {
            rawDisplayedCode = null
            currentProgress = 0
            totalProgress = 0
            isHotpAdvanceEnabled = true
            return@LaunchedEffect
        }

        val revealedAtElapsedMs = activeEntry.revealedAtElapsedRealtimeMs
        val hotpCooldownMs = TokenCardConfig.effectiveHotpCooldownMs()
        val pollIntervalMs = minOf(200L, (hotpCooldownMs / 3L).coerceAtLeast(50L))
        if (token.tokenType == OtpTokenType.HOTP) {
            isHotpAdvanceEnabled = (android.os.SystemClock.elapsedRealtime() - revealedAtElapsedMs) > hotpCooldownMs
        }

        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val raw = codes.currentCode
                if (raw == null) {
                    rawDisplayedCode = null
                    currentProgress = 0
                    totalProgress = 0
                    isHotpAdvanceEnabled = true
                    onCodeExpired(token.id)
                    break
                }
                rawDisplayedCode = raw
                currentProgress = codes.currentProgress
                totalProgress = codes.totalProgress
                if (!isHotpAdvanceEnabled && android.os.SystemClock.elapsedRealtime() - revealedAtElapsedMs > hotpCooldownMs) {
                    isHotpAdvanceEnabled = true
                }
                if (codes.isPersistent && isHotpAdvanceEnabled) {
                    break
                }
                delay(pollIntervalMs)
            }
        }
    }

    val liveTotpCode = if (isAlwaysRevealTotp) {
        // Subscribe this card to the shared synchronized clock ticker in Always reveal mode
        liveClockMillisProvider()
        onResolveLiveTotpCode(token)
    } else {
        null
    }

    val effectiveRawCode = if (isAlwaysRevealTotp) {
        liveTotpCode?.currentCode?.takeIf { it.isNotEmpty() }
    } else {
        rawDisplayedCode
    }
    val effectiveCurrentProgress = if (isAlwaysRevealTotp) {
        liveTotpCode?.currentProgress ?: 0
    } else {
        currentProgress
    }
    val effectiveTotalProgress = if (isAlwaysRevealTotp) {
        liveTotpCode?.totalProgress ?: 0
    } else {
        totalProgress
    }

    val displayedCode = remember(effectiveRawCode, tokenCodeGrouping) {
        effectiveRawCode?.let { TokenDisplayUtil.formatCodeForDisplay(it, tokenCodeGrouping) }
    }
    val isActive = displayedCode != null
    val isPersistentActiveCode = !isAlwaysRevealTotp && (activeEntry?.code?.isPersistent == true)
    val showTimer = isActive && !isPersistentActiveCode
    val canTapCard = !isDragging && (
        !isActive ||
            allowCopyWhenRevealed ||
            (tokenRevealMode == TokenRevealMode.TAP_TO_REVEAL && token.tokenType != OtpTokenType.HOTP)
        )
    val avatarAlpha by animateFloatAsState(
        targetValue = if (showTimer && tokenTimerStyle == TokenTimerStyle.CIRCLE) 0.14f else 1f,
        label = "tokenAvatarAlpha",
    )

    val containerColor = if (isDragging) {
        MaterialTheme.colorScheme.surfaceContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    val cardShape = tokenCardShape(tokenCardStyle)
    val progressBarClipShape = remember(tokenCardStyle) {
        if (tokenCardStyle == TokenCardStyle.COMPACT) {
            RoundedCornerShape(11.dp)
        } else {
            RoundedCornerShape(15.dp)
        }
    }

    OutlinedCard(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(enabled = canTapCard) { onCardClick(token) }
            .testTag(UiTestTags.tokenCardTag(token.id)),
        shape = cardShape,
        colors = CardDefaults.outlinedCardColors(containerColor = containerColor),
        border = BorderStroke(
            width = if (isDragging) 1.5.dp else 1.dp,
            color = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (tokenCardStyle == TokenCardStyle.COMPACT) {
                CompactTokenCardContent(
                    token = token,
                    displayedCode = displayedCode,
                    showTimer = showTimer,
                    currentProgress = effectiveCurrentProgress,
                    totalProgress = effectiveTotalProgress,
                    isHotpAdvanceEnabled = isHotpAdvanceEnabled,
                    isDragging = isDragging,
                    avatarAlpha = avatarAlpha,
                    imageRefreshVersion = imageRefreshVersion,
                    tokenTimerStyle = tokenTimerStyle,
                    menuExpanded = menuExpanded,
                    onMenuExpandedChange = { menuExpanded = it },
                    onAdvanceHotp = onAdvanceHotp,
                    onEdit = onEdit,
                    onDelete = onDelete,
                    onShareToOtherApps = onShareToOtherApps,
                    onShareQrCode = onShareQrCode,
                )
            } else {
                StandardTokenCardContent(
                    token = token,
                    displayedCode = displayedCode,
                    placeholder = placeholder,
                    isActive = isActive,
                    showTimer = showTimer,
                    currentProgress = effectiveCurrentProgress,
                    totalProgress = effectiveTotalProgress,
                    isHotpAdvanceEnabled = isHotpAdvanceEnabled,
                    isDragging = isDragging,
                    avatarAlpha = avatarAlpha,
                    imageRefreshVersion = imageRefreshVersion,
                    tokenTimerStyle = tokenTimerStyle,
                    menuExpanded = menuExpanded,
                    onMenuExpandedChange = { menuExpanded = it },
                    onAdvanceHotp = onAdvanceHotp,
                    onEdit = onEdit,
                    onDelete = onDelete,
                    onShareToOtherApps = onShareToOtherApps,
                    onShareQrCode = onShareQrCode,
                )
            }

            if (showTimer && tokenTimerStyle == TokenTimerStyle.PROGRESS_BAR) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(1.dp)
                        .clip(progressBarClipShape),
                ) {
                    OtpProgressBar(
                        currentProgress = effectiveCurrentProgress,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .testTag(UiTestTags.tokenProgressBarTag(token.id)),
                    )
                }
            }
        }
    }
}

@Composable
private fun StandardTokenCardContent(
    token: OtpToken,
    displayedCode: String?,
    placeholder: String,
    isActive: Boolean,
    showTimer: Boolean,
    currentProgress: Int,
    totalProgress: Int,
    isHotpAdvanceEnabled: Boolean,
    isDragging: Boolean,
    avatarAlpha: Float,
    imageRefreshVersion: Long,
    tokenTimerStyle: TokenTimerStyle,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onAdvanceHotp: (OtpToken) -> Unit,
    onEdit: (OtpToken) -> Unit,
    onDelete: (OtpToken) -> Unit,
    onShareToOtherApps: (OtpToken) -> Unit,
    onShareQrCode: (OtpToken) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 104.dp)
            .padding(start = 12.dp, top = 12.dp, end = 6.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TokenAvatarContainer(
            token = token,
            containerSize = 80.dp,
            containerCornerRadius = 18.dp,
            avatarSize = 64.dp,
            avatarAlpha = avatarAlpha,
            imageRefreshVersion = imageRefreshVersion,
            showProgressRing = showTimer && tokenTimerStyle == TokenTimerStyle.CIRCLE,
            currentProgress = currentProgress,
            totalProgress = totalProgress,
        )

        Spacer(modifier = Modifier.width(12.dp))

        val textToDisplay = displayedCode ?: placeholder
        val codeStyle = if (token.digits >= 8 || textToDisplay.length >= 9) {
            OtpCodeCompactTextStyle
        } else {
            OtpCodeTextStyle
        }

        val codeColor = if (isActive) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = textToDisplay,
                style = codeStyle.copy(color = codeColor),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = 14.sp,
                    maxFontSize = codeStyle.fontSize,
                    stepSize = 1.sp,
                ),
                modifier = Modifier.testTag(UiTestTags.tokenCodeTag(token.id)),
            )

            if (token.issuer.isNullOrBlank()) {
                Text(
                    text = token.label,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.Content,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = token.issuer.orEmpty(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.Content,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (token.label.isNotEmpty()) {
                    Text(
                        text = token.label,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            textDirection = TextDirection.Content,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (token.tokenType == OtpTokenType.HOTP) {
            HotpCounterBadge(
                token = token,
                isHotpAdvanceEnabled = isHotpAdvanceEnabled,
                isDragging = isDragging,
                onAdvanceHotp = onAdvanceHotp,
                compact = false,
                modifier = Modifier.padding(start = 6.dp, end = 2.dp),
            )
        }

        TokenOverflowMenuButton(
            token = token,
            buttonSize = 40.dp,
            menuExpanded = menuExpanded,
            onMenuExpandedChange = onMenuExpandedChange,
            onEdit = onEdit,
            onDelete = onDelete,
            onShareToOtherApps = onShareToOtherApps,
            onShareQrCode = onShareQrCode,
        )
    }
}

@Composable
private fun CompactTokenCardContent(
    token: OtpToken,
    displayedCode: String?,
    showTimer: Boolean,
    currentProgress: Int,
    totalProgress: Int,
    isHotpAdvanceEnabled: Boolean,
    isDragging: Boolean,
    avatarAlpha: Float,
    imageRefreshVersion: Long,
    tokenTimerStyle: TokenTimerStyle,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onAdvanceHotp: (OtpToken) -> Unit,
    onEdit: (OtpToken) -> Unit,
    onDelete: (OtpToken) -> Unit,
    onShareToOtherApps: (OtpToken) -> Unit,
    onShareQrCode: (OtpToken) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .padding(start = 10.dp, top = 6.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TokenAvatarContainer(
            token = token,
            containerSize = 44.dp,
            containerCornerRadius = 12.dp,
            avatarSize = 34.dp,
            avatarAlpha = avatarAlpha,
            imageRefreshVersion = imageRefreshVersion,
            showProgressRing = showTimer && tokenTimerStyle == TokenTimerStyle.CIRCLE,
            currentProgress = currentProgress,
            totalProgress = totalProgress,
        )

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            if (token.issuer.isNullOrBlank()) {
                Text(
                    text = token.label,
                    style = MaterialTheme.typography.titleSmall.copy(
                        textDirection = TextDirection.Content,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = token.issuer.orEmpty(),
                    style = MaterialTheme.typography.titleSmall.copy(
                        textDirection = TextDirection.Content,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (token.label.isNotEmpty()) {
                    Text(
                        text = token.label,
                        style = MaterialTheme.typography.bodySmall.copy(
                            textDirection = TextDirection.Content,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (displayedCode != null && token.tokenType == OtpTokenType.HOTP) {
            Spacer(modifier = Modifier.width(8.dp))
            val codeStyle = if (token.digits >= 8 || displayedCode.length >= 9) {
                OtpCodeCompactHotpDenseTextStyle
            } else {
                OtpCodeCompactHotpTextStyle
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(end = 2.dp),
            ) {
                BasicText(
                    text = displayedCode,
                    style = codeStyle.copy(color = MaterialTheme.colorScheme.primary),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    autoSize = TextAutoSize.StepBased(
                        minFontSize = 12.sp,
                        maxFontSize = codeStyle.fontSize,
                        stepSize = 1.sp,
                    ),
                    modifier = Modifier
                        .widthIn(max = 128.dp)
                        .testTag(UiTestTags.tokenCodeTag(token.id)),
                )
                HotpCounterBadge(
                    token = token,
                    isHotpAdvanceEnabled = isHotpAdvanceEnabled,
                    isDragging = isDragging,
                    onAdvanceHotp = onAdvanceHotp,
                    compact = true,
                    compactMinHeight = 24.dp,
                )
            }
        } else if (displayedCode != null) {
            Spacer(modifier = Modifier.width(8.dp))
            val codeStyle = if (token.digits >= 8 || displayedCode.length >= 9) {
                OtpCodeCompactRowDenseTextStyle
            } else {
                OtpCodeCompactRowTextStyle
            }
            BasicText(
                text = displayedCode,
                style = codeStyle.copy(color = MaterialTheme.colorScheme.primary),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = 12.sp,
                    maxFontSize = codeStyle.fontSize,
                    stepSize = 1.sp,
                ),
                modifier = Modifier
                    .padding(end = 2.dp)
                    .widthIn(max = 128.dp)
                    .testTag(UiTestTags.tokenCodeTag(token.id)),
            )
        } else if (token.tokenType == OtpTokenType.HOTP) {
            HotpCounterBadge(
                token = token,
                isHotpAdvanceEnabled = isHotpAdvanceEnabled,
                isDragging = isDragging,
                onAdvanceHotp = onAdvanceHotp,
                compact = true,
                compactMinHeight = 32.dp,
                modifier = Modifier.padding(start = 8.dp, end = 2.dp),
            )
        }

        TokenOverflowMenuButton(
            token = token,
            buttonSize = 36.dp,
            menuExpanded = menuExpanded,
            onMenuExpandedChange = onMenuExpandedChange,
            onEdit = onEdit,
            onDelete = onDelete,
            onShareToOtherApps = onShareToOtherApps,
            onShareQrCode = onShareQrCode,
        )
    }
}

@Composable
private fun TokenAvatarContainer(
    token: OtpToken,
    containerSize: Dp,
    containerCornerRadius: Dp,
    avatarSize: Dp,
    avatarAlpha: Float,
    imageRefreshVersion: Long,
    showProgressRing: Boolean,
    currentProgress: Int,
    totalProgress: Int,
) {
    Surface(
        modifier = Modifier.size(containerSize),
        shape = RoundedCornerShape(containerCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            TokenAvatar(
                token = token,
                size = avatarSize,
                alpha = avatarAlpha,
                imageRefreshVersion = imageRefreshVersion,
                modifier = Modifier.testTag(UiTestTags.tokenAvatarTag(token.id)),
            )

            if (showProgressRing) {
                OtpProgressRing(
                    currentProgress = currentProgress,
                    totalProgress = totalProgress,
                    isHotp = token.tokenType == OtpTokenType.HOTP,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(UiTestTags.tokenProgressRingTag(token.id)),
                )
            }
        }
    }
}

@Composable
private fun HotpCounterBadge(
    token: OtpToken,
    isHotpAdvanceEnabled: Boolean,
    isDragging: Boolean,
    onAdvanceHotp: (OtpToken) -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
    compactMinHeight: Dp = 26.dp,
) {
    val displayCounter = remember(token.counter) {
        TokenDisplayUtil.formatHotpCounter(token.counter)
    }
    val counterDesc = "${stringResource(R.string.counter)}: $displayCounter"
    val canAdvanceHotp = isHotpAdvanceEnabled && !isDragging
    val counterBadgeAlpha by animateFloatAsState(
        targetValue = if (isHotpAdvanceEnabled) 1f else 0.45f,
        label = "hotpCounterBadgeAlpha",
    )
    val counterShape = if (compact) RoundedCornerShape(8.dp) else RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier
            .graphicsLayer { alpha = counterBadgeAlpha }
            .clip(counterShape)
            .clickable(
                enabled = canAdvanceHotp,
                role = Role.Button,
            ) {
                onAdvanceHotp(token)
            }
            .semantics { contentDescription = counterDesc }
            .testTag(UiTestTags.tokenCounterContainerTag(token.id)),
        shape = counterShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        if (compact) {
            Row(
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = compactMinHeight)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.counter_symbol),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = displayCounter,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Bold,
                        textDirection = TextDirection.Ltr,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.testTag(UiTestTags.tokenCounterValueTag(token.id)),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .defaultMinSize(minWidth = 42.dp, minHeight = 46.dp)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.counter_symbol),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = displayCounter,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        textDirection = TextDirection.Ltr,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.testTag(UiTestTags.tokenCounterValueTag(token.id)),
                )
            }
        }
    }
}

@Composable
private fun TokenOverflowMenuButton(
    token: OtpToken,
    buttonSize: Dp,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onEdit: (OtpToken) -> Unit,
    onDelete: (OtpToken) -> Unit,
    onShareToOtherApps: (OtpToken) -> Unit,
    onShareQrCode: (OtpToken) -> Unit,
) {
    Box {
        IconButton(
            onClick = { onMenuExpandedChange(true) },
            modifier = Modifier
                .size(buttonSize)
                .testTag(UiTestTags.tokenMenuButtonTag(token.id)),
        ) {
            Icon(
                painter = painterResource(R.drawable.more_vert_24px),
                contentDescription = stringResource(R.string.edit),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { onMenuExpandedChange(false) },
        ) {
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.edit)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.edit_16px),
                        contentDescription = null,
                    )
                },
                onClick = {
                    onMenuExpandedChange(false)
                    onEdit(token)
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.delete)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_delete_24px),
                        contentDescription = null,
                    )
                },
                onClick = {
                    onMenuExpandedChange(false)
                    onDelete(token)
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.share_to_other_apps)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_share_24px),
                        contentDescription = null,
                    )
                },
                onClick = {
                    onMenuExpandedChange(false)
                    onShareToOtherApps(token)
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.share_qr_code)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_qr_code_24px),
                        contentDescription = null,
                    )
                },
                onClick = {
                    onMenuExpandedChange(false)
                    onShareQrCode(token)
                },
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun TokenCardLightPreview() {
    val sampleHotp = OtpTokenFactory.create(
        type = OtpTokenType.HOTP,
        issuer = "GitHub",
        label = "octocat@github.com",
        secret = "JBSWY3DPEHPK3PXP",
        initialCounter = 42L,
    ).copy(id = 1L)
    FreeOtpTheme(themeMode = ThemeMode.LIGHT) {
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.padding(12.dp)) {
            TokenCard(
                token = sampleHotp,
                activeEntry = null,
                imageRefreshVersion = 0L,
                isDragging = false,
                onCardClick = {},
                onCodeExpired = {},
                onEdit = {},
                onDelete = {},
                onShareToOtherApps = {},
                onShareQrCode = {},
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CompactTokenCardPreview() {
    val sampleTotp = OtpTokenFactory.create(
        type = OtpTokenType.TOTP,
        issuer = "GitHub",
        label = "octocat@github.com",
        secret = "JBSWY3DPEHPK3PXP",
    ).copy(id = 1L)
    val sampleHotp = OtpTokenFactory.create(
        type = OtpTokenType.HOTP,
        issuer = "Cloudflare",
        label = "admin@company.example.com",
        secret = "JBSWY3DPEHPK3PXP",
        initialCounter = 42L,
    ).copy(id = 2L)
    FreeOtpTheme(themeMode = ThemeMode.LIGHT) {
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.padding(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TokenCard(
                    token = sampleTotp,
                    activeEntry = null,
                    imageRefreshVersion = 0L,
                    isDragging = false,
                    tokenCardStyle = TokenCardStyle.COMPACT,
                    onCardClick = {},
                    onCodeExpired = {},
                    onEdit = {},
                    onDelete = {},
                    onShareToOtherApps = {},
                    onShareQrCode = {},
                )
                TokenCard(
                    token = sampleHotp,
                    activeEntry = null,
                    imageRefreshVersion = 0L,
                    isDragging = false,
                    tokenCardStyle = TokenCardStyle.COMPACT,
                    onCardClick = {},
                    onCodeExpired = {},
                    onEdit = {},
                    onDelete = {},
                    onShareToOtherApps = {},
                    onShareQrCode = {},
                )
            }
        }
    }
}
