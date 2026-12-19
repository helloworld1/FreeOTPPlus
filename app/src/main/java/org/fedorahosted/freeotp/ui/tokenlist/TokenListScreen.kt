package org.fedorahosted.freeotp.ui.tokenlist

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.AuthMode
import org.fedorahosted.freeotp.data.OtpToken
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.fedorahosted.freeotp.data.TokenSortOrder
import org.fedorahosted.freeotp.data.legacy.TokenCode
import org.fedorahosted.freeotp.ui.MainViewModel
import org.fedorahosted.freeotp.ui.components.UiTestTags
import org.fedorahosted.freeotp.ui.theme.FreeOtpTheme
import org.fedorahosted.freeotp.util.CopyToClipboardMode
import org.fedorahosted.freeotp.util.ThemeMode
import org.fedorahosted.freeotp.util.TokenCardStyle
import org.fedorahosted.freeotp.util.TokenCodeGrouping
import org.fedorahosted.freeotp.util.TokenRevealMode
import org.fedorahosted.freeotp.util.TokenTimerStyle

private enum class OverflowSubMenu {
    ROOT,
    IMPORT,
    EXPORT,
    SORT,
    VISUAL,
    THEME,
    TOKEN_TIMER_STYLE,
    TOKEN_CARD_STYLE,
    TOKEN_REVEAL_MODE,
    TOKEN_CODE_GROUPING,
    AUTH_MODE,
    COPY_TO_CLIPBOARD,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TokenListScreen(
    listState: MainViewModel.TokenListState,
    searchQuery: String,
    selectedCategory: String?,
    availableCategories: List<String>,
    activeTokenCodes: Map<Long, MainViewModel.ActiveTokenCodeEntry>,
    imageRefreshVersion: Long,
    themeMode: ThemeMode,
    authMode: AuthMode,
    copyToClipboardMode: CopyToClipboardMode,
    snackbarHostState: SnackbarHostState,
    onSearchQueryChange: (String) -> Unit,
    onSelectCategory: (String?) -> Unit,
    onTokenCardClick: (OtpToken) -> Unit,
    onTokenCodeExpired: (Long) -> Unit,
    onCommitTokenReorder: (List<Pair<Long, Long>>) -> Unit,
    onEditToken: (OtpToken) -> Unit,
    onDeleteToken: (OtpToken) -> Unit,
    onShareToOtherApps: (OtpToken) -> Unit,
    onShareQrCode: (OtpToken) -> Unit,
    onNavigateToScanQr: () -> Unit,
    onNavigateToAddToken: () -> Unit,
    onNavigateToAbout: () -> Unit,
    onImportJson: () -> Unit,
    onImportKeyUri: () -> Unit,
    onImportTokenImages: () -> Unit,
    onImportFreeOtpBackup: () -> Unit,
    onImportAegisJson: () -> Unit,
    onExportJson: () -> Unit,
    onExportKeyUri: () -> Unit,
    onExportTokenImages: () -> Unit,
    onRequestSort: (TokenSortOrder) -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSelectAuthMode: (AuthMode) -> Unit,
    onSelectCopyToClipboardMode: (CopyToClipboardMode) -> Unit,
    onQuitAndLock: () -> Unit,
    modifier: Modifier = Modifier,
    tokenTimerStyle: TokenTimerStyle = TokenTimerStyle.CIRCLE,
    onSelectTokenTimerStyle: (TokenTimerStyle) -> Unit = {},
    tokenCardStyle: TokenCardStyle = TokenCardStyle.STANDARD,
    onSelectTokenCardStyle: (TokenCardStyle) -> Unit = {},
    tokenRevealMode: TokenRevealMode = TokenRevealMode.TAP_TO_REVEAL,
    onSelectTokenRevealMode: (TokenRevealMode) -> Unit = {},
    onResolveLiveTotpCode: (OtpToken) -> TokenCode? = { null },
    tokenCodeGrouping: TokenCodeGrouping = TokenCodeGrouping.TWO_GROUPS,
    onSelectTokenCodeGrouping: (TokenCodeGrouping) -> Unit = {},
    onAdvanceHotp: (OtpToken) -> Unit = onTokenCardClick,
    onPasteKeyUri: () -> Unit = {},
    scrollToTokenRequest: MainViewModel.ScrollToTokenRequest? = null,
    onConsumeScrollToTokenRequest: (Long) -> Unit = {},
    initialFabMenuExpanded: Boolean = false,
) {
    val gridState = rememberLazyGridState()
    val reorderState = rememberReorderableGridState(
        tokens = listState.tokens,
        gridState = gridState,
        onCommitMovePairs = onCommitTokenReorder,
    )

    val lifecycleOwner = LocalLifecycleOwner.current
    val liveClockMillis = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(tokenRevealMode, listState.isAuthenticated, lifecycleOwner) {
        if (tokenRevealMode != TokenRevealMode.ALWAYS_REVEAL || !listState.isAuthenticated) {
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                liveClockMillis.longValue = System.currentTimeMillis()
                delay(200L)
            }
        }
    }

    var isSearchExpanded by rememberSaveable { mutableStateOf(searchQuery.isNotEmpty()) }

    LaunchedEffect(scrollToTokenRequest, reorderState.displayedTokens, listState.isAuthenticated) {
        val request = scrollToTokenRequest ?: return@LaunchedEffect
        if (!listState.isAuthenticated) return@LaunchedEffect
        val targetIndex = reorderState.displayedTokens.indexOfFirst { it.id == request.tokenId }
        if (targetIndex < 0) return@LaunchedEffect
        if (searchQuery.isEmpty() && isSearchExpanded) {
            isSearchExpanded = false
        }
        gridState.scrollToItem(targetIndex)
        withFrameNanos { }
        val settledIndex = reorderState.displayedTokens.indexOfFirst { it.id == request.tokenId }
        if (settledIndex >= 0) {
            val isTargetVisible = gridState.layoutInfo.visibleItemsInfo.any { it.index == settledIndex }
            val isTopShifted = settledIndex == 0 &&
                (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0)
            if (!isTargetVisible || isTopShifted) {
                gridState.scrollToItem(settledIndex)
            }
        }
        onConsumeScrollToTokenRequest(request.requestId)
    }

    var requestSearchFocus by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var currentSubMenu by remember { mutableStateOf(OverflowSubMenu.ROOT) }
    var isFabMenuExpanded by rememberSaveable { mutableStateOf(initialFabMenuExpanded) }

    LaunchedEffect(listState.isAuthenticated) {
        if (!listState.isAuthenticated) {
            isFabMenuExpanded = false
        }
    }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isNotEmpty()) {
            isSearchExpanded = true
        }
    }

    LaunchedEffect(isSearchExpanded, requestSearchFocus) {
        if (isSearchExpanded && requestSearchFocus) {
            requestSearchFocus = false
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    BackHandler(enabled = listState.isAuthenticated && isSearchExpanded) {
        onSearchQueryChange("")
        isSearchExpanded = false
    }

    BackHandler(enabled = listState.isAuthenticated && isFabMenuExpanded) {
        isFabMenuExpanded = false
    }

    val closeMenu = {
        menuExpanded = false
        currentSubMenu = OverflowSubMenu.ROOT
    }

    Box(modifier = modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (listState.isAuthenticated && isSearchExpanded) {
                        IconButton(
                            onClick = {
                                onSearchQueryChange("")
                                isSearchExpanded = false
                            },
                            modifier = Modifier.testTag(UiTestTags.SEARCH_COLLAPSE_BUTTON),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.arrow_back_24px),
                                contentDescription = stringResource(R.string.cancel_text),
                            )
                        }
                    }
                },
                title = {
                    if (listState.isAuthenticated && isSearchExpanded) {
                        TextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            placeholder = {
                                Text(
                                    text = stringResource(android.R.string.search_go),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            trailingIcon = if (searchQuery.isNotEmpty()) {
                                {
                                    IconButton(
                                        onClick = { onSearchQueryChange("") },
                                        modifier = Modifier.testTag(UiTestTags.SEARCH_CLEAR_BUTTON),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_close_24px),
                                            contentDescription = stringResource(R.string.cancel_text),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester)
                                .testTag(UiTestTags.SEARCH_FIELD),
                        )
                    } else {
                        val titleStyle = MaterialTheme.typography.titleLarge
                        BasicText(
                            text = stringResource(R.string.app_name),
                            style = titleStyle.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                textDirection = androidx.compose.ui.text.style.TextDirection.Ltr,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            autoSize = TextAutoSize.StepBased(
                                minFontSize = 15.sp,
                                maxFontSize = titleStyle.fontSize,
                                stepSize = 1.sp,
                            ),
                            modifier = Modifier.testTag(UiTestTags.APP_TITLE),
                        )
                    }
                },
                actions = {
                    if (listState.isAuthenticated) {
                        if (!isSearchExpanded) {
                            IconButton(
                                onClick = {
                                    isSearchExpanded = true
                                    requestSearchFocus = true
                                },
                                modifier = Modifier.testTag(UiTestTags.SEARCH_BUTTON),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_search_24px),
                                    contentDescription = stringResource(android.R.string.search_go),
                                )
                            }
                        }

                        val isFilterActive = selectedCategory != null
                        Box {
                            IconButton(
                                onClick = { filterMenuExpanded = true },
                                modifier = Modifier
                                    .semantics { selected = isFilterActive }
                                    .testTag(UiTestTags.CATEGORY_FILTER_BUTTON),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.filter_list_24px),
                                    contentDescription = stringResource(R.string.category),
                                    tint = if (isFilterActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            }

                            CategoryFilterDropdownMenu(
                                expanded = filterMenuExpanded,
                                selectedCategory = selectedCategory,
                                availableCategories = availableCategories,
                                onSelectCategory = { category ->
                                    filterMenuExpanded = false
                                    onSelectCategory(category)
                                },
                                onDismiss = { filterMenuExpanded = false },
                            )
                        }

                        if (authMode != AuthMode.NONE && !isSearchExpanded) {
                            IconButton(
                                onClick = onQuitAndLock,
                                modifier = Modifier.testTag(UiTestTags.QUIT_AND_LOCK_BUTTON),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.lock_24px),
                                    contentDescription = stringResource(R.string.quit_and_lock),
                                )
                            }
                        }

                        Box {
                            IconButton(
                                onClick = {
                                    currentSubMenu = OverflowSubMenu.ROOT
                                    menuExpanded = true
                                },
                                modifier = Modifier.testTag(UiTestTags.OVERFLOW_MENU_BUTTON),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.more_vert_24px),
                                    contentDescription = null,
                                )
                            }

                            TokenListOverflowMenu(
                                expanded = menuExpanded,
                                currentSubMenu = currentSubMenu,
                                themeMode = themeMode,
                                tokenTimerStyle = tokenTimerStyle,
                                tokenCardStyle = tokenCardStyle,
                                tokenRevealMode = tokenRevealMode,
                                tokenCodeGrouping = tokenCodeGrouping,
                                authMode = authMode,
                                copyToClipboardMode = copyToClipboardMode,
                                onSubMenuChange = { currentSubMenu = it },
                                onDismiss = closeMenu,
                                onImportJson = {
                                    closeMenu()
                                    onImportJson()
                                },
                                onImportKeyUri = {
                                    closeMenu()
                                    onImportKeyUri()
                                },
                                onImportTokenImages = {
                                    closeMenu()
                                    onImportTokenImages()
                                },
                                onImportFreeOtpBackup = {
                                    closeMenu()
                                    onImportFreeOtpBackup()
                                },
                                onImportAegisJson = {
                                    closeMenu()
                                    onImportAegisJson()
                                },
                                onExportJson = {
                                    closeMenu()
                                    onExportJson()
                                },
                                onExportKeyUri = {
                                    closeMenu()
                                    onExportKeyUri()
                                },
                                onExportTokenImages = {
                                    closeMenu()
                                    onExportTokenImages()
                                },
                                onRequestSort = { order ->
                                    closeMenu()
                                    onRequestSort(order)
                                },
                                onSelectThemeMode = { mode ->
                                    closeMenu()
                                    onSelectThemeMode(mode)
                                },
                                onSelectTokenTimerStyle = { style ->
                                    closeMenu()
                                    onSelectTokenTimerStyle(style)
                                },
                                onSelectTokenCardStyle = { style ->
                                    closeMenu()
                                    onSelectTokenCardStyle(style)
                                },
                                onSelectTokenRevealMode = { mode ->
                                    closeMenu()
                                    onSelectTokenRevealMode(mode)
                                },
                                onSelectTokenCodeGrouping = { grouping ->
                                    closeMenu()
                                    onSelectTokenCodeGrouping(grouping)
                                },
                                onSelectAuthMode = { mode ->
                                    closeMenu()
                                    onSelectAuthMode(mode)
                                },
                                onSelectCopyToClipboardMode = { mode ->
                                    closeMenu()
                                    onSelectCopyToClipboardMode(mode)
                                },
                                onNavigateToAbout = {
                                    closeMenu()
                                    onNavigateToAbout()
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                modifier = Modifier.testTag(UiTestTags.TOP_APP_BAR),
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars),
            )
        },
        floatingActionButton = {
            if (listState.isAuthenticated) {
                // Reserve M3 FAB clearance so SnackbarHost positions above the collapsed FAB
                Spacer(
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .size(56.dp),
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { innerPadding ->
        if (!listState.isAuthenticated) {
            return@Scaffold
        }

        val displayedTokens = reorderState.displayedTokens
        if (displayedTokens.isEmpty()) {
            val emptyMessageRes = if (listState.hasInstalledTokens || listState.hasActiveFilterOrSearch) {
                R.string.no_matching_tokens
            } else {
                R.string.no_keys
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        painter = painterResource(R.drawable.ic_qr_code_24px),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(emptyMessageRes),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag(UiTestTags.EMPTY_VIEW),
                    )
                }
            }
        } else {
            val cardShape = tokenCardShape(tokenCardStyle)
            val gridVerticalSpacing = if (tokenCardStyle == TokenCardStyle.COMPACT) 6.dp else 10.dp
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 320.dp),
                state = gridState,
                contentPadding = PaddingValues(
                    start = 12.dp,
                    top = 6.dp,
                    end = 12.dp,
                    bottom = 96.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(gridVerticalSpacing),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .reorderableTokenGrid(reorderState)
                    .testTag(UiTestTags.TOKEN_LIST),
            ) {
                items(
                    items = displayedTokens,
                    key = { it.id },
                ) { token ->
                    val isDragging = reorderState.draggedTokenId == token.id
                    val isManipulated = reorderState.isItemManipulated(token.id)
                    val dragScale by animateFloatAsState(
                        targetValue = if (isDragging) 1.03f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "tokenDragScale",
                    )
                    val dragElevation by animateDpAsState(
                        targetValue = if (isDragging) 10.dp else 0.dp,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "tokenDragElevation",
                    )
                    TokenCard(
                        token = token,
                        activeEntry = activeTokenCodes[token.id],
                        imageRefreshVersion = imageRefreshVersion,
                        isDragging = isDragging,
                        tokenTimerStyle = tokenTimerStyle,
                        tokenCardStyle = tokenCardStyle,
                        tokenRevealMode = tokenRevealMode,
                        tokenCodeGrouping = tokenCodeGrouping,
                        allowCopyWhenRevealed = copyToClipboardMode != CopyToClipboardMode.OFF,
                        liveClockMillisProvider = { liveClockMillis.longValue },
                        onResolveLiveTotpCode = onResolveLiveTotpCode,
                        onCardClick = onTokenCardClick,
                        onAdvanceHotp = onAdvanceHotp,
                        onCodeExpired = onTokenCodeExpired,
                        onEdit = onEditToken,
                        onDelete = onDeleteToken,
                        onShareToOtherApps = onShareToOtherApps,
                        onShareQrCode = onShareQrCode,
                        modifier = Modifier
                            .then(
                                if (!isManipulated) {
                                    Modifier.animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                            visibilityThreshold = IntOffset.VisibilityThreshold,
                                        ),
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .zIndex(if (isManipulated) 1f else 0f)
                            .graphicsLayer {
                                val translation = reorderState.translationFor(token.id)
                                translationX = translation.x
                                translationY = translation.y
                                scaleX = dragScale
                                scaleY = dragScale
                                shadowElevation = dragElevation.toPx()
                                shape = cardShape
                                clip = false
                            },
                    )
                }
            }
        }
    }

    val dismissLabel = stringResource(R.string.cancel_text)
    AnimatedVisibility(
        visible = listState.isAuthenticated && isFabMenuExpanded,
        enter = fadeIn(animationSpec = tween(durationMillis = 150)),
        exit = fadeOut(animationSpec = tween(durationMillis = 120)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { isFabMenuExpanded = false })
                }
                .semantics {
                    contentDescription = dismissLabel
                    onClick {
                        isFabMenuExpanded = false
                        true
                    }
                }
                .testTag(UiTestTags.FAB_MENU_SCRIM),
        )
    }

    if (listState.isAuthenticated) {
        TokenListFabMenu(
            expanded = isFabMenuExpanded,
            onExpandedChange = { expanded ->
                if (expanded) {
                    snackbarHostState.currentSnackbarData?.dismiss()
                }
                isFabMenuExpanded = expanded
            },
            onAddToken = {
                isFabMenuExpanded = false
                onNavigateToAddToken()
            },
            onPasteKeyUri = {
                isFabMenuExpanded = false
                onPasteKeyUri()
            },
            onScanQr = {
                isFabMenuExpanded = false
                onNavigateToScanQr()
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(
                    WindowInsets.systemBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                )
                .padding(16.dp),
        )
    }
    }
}

@Composable
private fun TokenListFabMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onAddToken: () -> Unit,
    onPasteKeyUri: () -> Unit,
    onScanQr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val menuTransformOrigin = remember(isRtl) {
        TransformOrigin(pivotFractionX = if (isRtl) 0f else 1f, pivotFractionY = 1f)
    }
    val expandProgress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "fabMenuExpandProgress",
    )
    val fabCornerRadius = lerp(16.dp, 28.dp, expandProgress)
    val fabContainerColor = lerp(
        MaterialTheme.colorScheme.primaryContainer,
        MaterialTheme.colorScheme.primary,
        expandProgress,
    )
    val fabContentColor = lerp(
        MaterialTheme.colorScheme.onPrimaryContainer,
        MaterialTheme.colorScheme.onPrimary,
        expandProgress,
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.Bottom,
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(animationSpec = tween(durationMillis = 150)) +
                expandVertically(
                    expandFrom = Alignment.Bottom,
                    clip = false,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                ) +
                scaleIn(
                    initialScale = 0.85f,
                    transformOrigin = menuTransformOrigin,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                ),
            exit = fadeOut(animationSpec = tween(durationMillis = 120)) +
                shrinkVertically(
                    shrinkTowards = Alignment.Bottom,
                    clip = false,
                    animationSpec = tween(durationMillis = 150),
                ) +
                scaleOut(
                    targetScale = 0.85f,
                    transformOrigin = menuTransformOrigin,
                    animationSpec = tween(durationMillis = 150),
                ),
        ) {
            Column(
                horizontalAlignment = Alignment.End,
            ) {
                FabMenuActionItem(
                    iconRes = R.drawable.add_24px,
                    labelRes = R.string.add_token,
                    onClick = onAddToken,
                    modifier = Modifier.testTag(UiTestTags.FAB_ADD_TOKEN_ITEM),
                )
                Spacer(modifier = Modifier.height(10.dp))
                FabMenuActionItem(
                    iconRes = R.drawable.content_paste_24px,
                    labelRes = R.string.paste_key_uri,
                    onClick = onPasteKeyUri,
                    modifier = Modifier.testTag(UiTestTags.FAB_PASTE_URI_ITEM),
                )
                Spacer(modifier = Modifier.height(10.dp))
                FabMenuActionItem(
                    iconRes = R.drawable.ic_qr_code_24px,
                    labelRes = R.string.scan_qr_code,
                    onClick = onScanQr,
                    modifier = Modifier.testTag(UiTestTags.FAB_SCAN_QR_ITEM),
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }

        val toggleContentDescription = if (expanded) {
            stringResource(R.string.cancel_text)
        } else {
            stringResource(R.string.add)
        }

        Surface(
            onClick = { onExpandedChange(!expanded) },
            shape = RoundedCornerShape(fabCornerRadius),
            color = fabContainerColor,
            contentColor = fabContentColor,
            shadowElevation = 6.dp,
            tonalElevation = 3.dp,
            modifier = Modifier
                .size(56.dp)
                .semantics {
                    role = Role.Button
                    selected = expanded
                }
                .testTag(UiTestTags.FAB_MENU_BUTTON),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.add_24px),
                    contentDescription = if (!expanded) toggleContentDescription else null,
                    modifier = Modifier
                        .size(24.dp)
                        .graphicsLayer {
                            rotationZ = 45f * expandProgress
                            alpha = 1f - expandProgress
                        },
                )
                Icon(
                    painter = painterResource(R.drawable.ic_close_24px),
                    contentDescription = if (expanded) toggleContentDescription else null,
                    modifier = Modifier
                        .size(24.dp)
                        .graphicsLayer {
                            rotationZ = -45f * (1f - expandProgress)
                            alpha = expandProgress
                        },
                )
            }
        }
    }
}

@Composable
private fun FabMenuActionItem(
    @DrawableRes iconRes: Int,
    @StringRes labelRes: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shadowElevation = 4.dp,
        tonalElevation = 3.dp,
        modifier = modifier.semantics { role = Role.Button },
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 52.dp)
                .padding(start = 16.dp, top = 12.dp, end = 20.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CategoryFilterDropdownMenu(
    expanded: Boolean,
    selectedCategory: String?,
    availableCategories: List<String>,
    onSelectCategory: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(UiTestTags.CATEGORY_FILTER_MENU),
    ) {
        val allSelected = selectedCategory == null
        CategoryFilterRadioRow(
            label = stringResource(R.string.all_categories),
            selected = allSelected,
            testTag = UiTestTags.CATEGORY_FILTER_ALL,
            onClick = { onSelectCategory(null) },
        )

        val uncatSelected = selectedCategory == MainViewModel.CATEGORY_UNCATEGORIZED
        CategoryFilterRadioRow(
            label = stringResource(R.string.uncategorized),
            selected = uncatSelected,
            testTag = UiTestTags.CATEGORY_FILTER_UNCATEGORIZED,
            onClick = { onSelectCategory(MainViewModel.CATEGORY_UNCATEGORIZED) },
        )

        if (availableCategories.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            availableCategories.forEach { category ->
                val catSelected = selectedCategory != null &&
                    selectedCategory != MainViewModel.CATEGORY_UNCATEGORIZED &&
                    selectedCategory.equals(category, ignoreCase = true)
                CategoryFilterRadioRow(
                    label = category,
                    selected = catSelected,
                    testTag = UiTestTags.categoryFilterItemTag(category),
                    onClick = { onSelectCategory(category) },
                )
            }
        }
    }
}

@Composable
private fun CategoryFilterRadioRow(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun TokenListOverflowMenu(
    expanded: Boolean,
    currentSubMenu: OverflowSubMenu,
    themeMode: ThemeMode,
    tokenTimerStyle: TokenTimerStyle,
    tokenCardStyle: TokenCardStyle,
    tokenRevealMode: TokenRevealMode,
    tokenCodeGrouping: TokenCodeGrouping,
    authMode: AuthMode,
    copyToClipboardMode: CopyToClipboardMode,
    onSubMenuChange: (OverflowSubMenu) -> Unit,
    onDismiss: () -> Unit,
    onImportJson: () -> Unit,
    onImportKeyUri: () -> Unit,
    onImportTokenImages: () -> Unit,
    onImportFreeOtpBackup: () -> Unit,
    onImportAegisJson: () -> Unit,
    onExportJson: () -> Unit,
    onExportKeyUri: () -> Unit,
    onExportTokenImages: () -> Unit,
    onRequestSort: (TokenSortOrder) -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSelectTokenTimerStyle: (TokenTimerStyle) -> Unit,
    onSelectTokenCardStyle: (TokenCardStyle) -> Unit,
    onSelectTokenRevealMode: (TokenRevealMode) -> Unit,
    onSelectTokenCodeGrouping: (TokenCodeGrouping) -> Unit,
    onSelectAuthMode: (AuthMode) -> Unit,
    onSelectCopyToClipboardMode: (CopyToClipboardMode) -> Unit,
    onNavigateToAbout: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(UiTestTags.OVERFLOW_MENU),
    ) {
        when (currentSubMenu) {
            OverflowSubMenu.ROOT -> {
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.import_text)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.download_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.IMPORT) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.export_text)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.upload_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.EXPORT) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.sort)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.sort_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.SORT) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.visual)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_visual_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.VISUAL) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.authentication_mode)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_security_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.AUTH_MODE) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.copy_to_clipboard)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.content_copy_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.COPY_TO_CLIPBOARD) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.about_freeotp)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.info_24px), contentDescription = null)
                    },
                    onClick = onNavigateToAbout,
                )
            }

            OverflowSubMenu.IMPORT -> {
                SubMenuHeader(
                    titleRes = R.string.import_text,
                    onBack = { onSubMenuChange(OverflowSubMenu.ROOT) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.import_json_format)) },
                    onClick = onImportJson,
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.import_key_uri_format)) },
                    onClick = onImportKeyUri,
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.import_token_images)) },
                    onClick = onImportTokenImages,
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.import_freeotp_backup)) },
                    onClick = onImportFreeOtpBackup,
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.import_aegis_json)) },
                    onClick = onImportAegisJson,
                )
            }

            OverflowSubMenu.EXPORT -> {
                SubMenuHeader(
                    titleRes = R.string.export_text,
                    onBack = { onSubMenuChange(OverflowSubMenu.ROOT) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.export_json_format)) },
                    onClick = onExportJson,
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.export_key_uri_format)) },
                    onClick = onExportKeyUri,
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.export_token_images)) },
                    onClick = onExportTokenImages,
                )
            }

            OverflowSubMenu.SORT -> {
                SubMenuHeader(
                    titleRes = R.string.sort,
                    onBack = { onSubMenuChange(OverflowSubMenu.ROOT) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.sort_by_account_asc)) },
                    onClick = { onRequestSort(TokenSortOrder.ACCOUNT_ASC) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.sort_by_account_desc)) },
                    onClick = { onRequestSort(TokenSortOrder.ACCOUNT_DESC) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.sort_by_issuer_asc)) },
                    onClick = { onRequestSort(TokenSortOrder.ISSUER_ASC) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.sort_by_issuer_desc)) },
                    onClick = { onRequestSort(TokenSortOrder.ISSUER_DESC) },
                )
            }

            OverflowSubMenu.VISUAL -> {
                SubMenuHeader(
                    titleRes = R.string.visual,
                    onBack = { onSubMenuChange(OverflowSubMenu.ROOT) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.theme)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_theme_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.THEME) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.token_timer_style)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_timer_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.TOKEN_TIMER_STYLE) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.token_card_style)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_token_style_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.TOKEN_CARD_STYLE) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.token_reveal_mode)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_visibility_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.TOKEN_REVEAL_MODE) },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.token_code_grouping)) },
                    leadingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_code_grouping_24px), contentDescription = null)
                    },
                    trailingIcon = {
                        Icon(painter = painterResource(R.drawable.ic_chevron_right_24px), contentDescription = null)
                    },
                    onClick = { onSubMenuChange(OverflowSubMenu.TOKEN_CODE_GROUPING) },
                )
            }

            OverflowSubMenu.THEME -> {
                SubMenuHeader(
                    titleRes = R.string.theme,
                    onBack = { onSubMenuChange(OverflowSubMenu.VISUAL) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.theme_system,
                    selected = themeMode == ThemeMode.SYSTEM,
                    onClick = { onSelectThemeMode(ThemeMode.SYSTEM) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.theme_light,
                    selected = themeMode == ThemeMode.LIGHT,
                    onClick = { onSelectThemeMode(ThemeMode.LIGHT) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.theme_dark,
                    selected = themeMode == ThemeMode.DARK,
                    onClick = { onSelectThemeMode(ThemeMode.DARK) },
                )
            }

            OverflowSubMenu.TOKEN_TIMER_STYLE -> {
                SubMenuHeader(
                    titleRes = R.string.token_timer_style,
                    onBack = { onSubMenuChange(OverflowSubMenu.VISUAL) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.timer_style_circle,
                    selected = tokenTimerStyle == TokenTimerStyle.CIRCLE,
                    onClick = { onSelectTokenTimerStyle(TokenTimerStyle.CIRCLE) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.timer_style_progress_bar,
                    selected = tokenTimerStyle == TokenTimerStyle.PROGRESS_BAR,
                    onClick = { onSelectTokenTimerStyle(TokenTimerStyle.PROGRESS_BAR) },
                )
            }

            OverflowSubMenu.TOKEN_CARD_STYLE -> {
                SubMenuHeader(
                    titleRes = R.string.token_card_style,
                    onBack = { onSubMenuChange(OverflowSubMenu.VISUAL) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.card_style_standard,
                    selected = tokenCardStyle == TokenCardStyle.STANDARD,
                    onClick = { onSelectTokenCardStyle(TokenCardStyle.STANDARD) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.card_style_compact,
                    selected = tokenCardStyle == TokenCardStyle.COMPACT,
                    onClick = { onSelectTokenCardStyle(TokenCardStyle.COMPACT) },
                )
            }

            OverflowSubMenu.TOKEN_REVEAL_MODE -> {
                SubMenuHeader(
                    titleRes = R.string.token_reveal_mode,
                    onBack = { onSubMenuChange(OverflowSubMenu.VISUAL) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.reveal_mode_tap,
                    selected = tokenRevealMode == TokenRevealMode.TAP_TO_REVEAL,
                    onClick = { onSelectTokenRevealMode(TokenRevealMode.TAP_TO_REVEAL) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.reveal_mode_always,
                    selected = tokenRevealMode == TokenRevealMode.ALWAYS_REVEAL,
                    onClick = { onSelectTokenRevealMode(TokenRevealMode.ALWAYS_REVEAL) },
                )
            }

            OverflowSubMenu.TOKEN_CODE_GROUPING -> {
                SubMenuHeader(
                    titleRes = R.string.token_code_grouping,
                    onBack = { onSubMenuChange(OverflowSubMenu.VISUAL) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.code_grouping_two_groups,
                    selected = tokenCodeGrouping == TokenCodeGrouping.TWO_GROUPS,
                    onClick = { onSelectTokenCodeGrouping(TokenCodeGrouping.TWO_GROUPS) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.code_grouping_three_groups,
                    selected = tokenCodeGrouping == TokenCodeGrouping.THREE_GROUPS,
                    onClick = { onSelectTokenCodeGrouping(TokenCodeGrouping.THREE_GROUPS) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.code_grouping_none,
                    selected = tokenCodeGrouping == TokenCodeGrouping.NONE,
                    onClick = { onSelectTokenCodeGrouping(TokenCodeGrouping.NONE) },
                )
            }

            OverflowSubMenu.AUTH_MODE -> {
                SubMenuHeader(
                    titleRes = R.string.authentication_mode,
                    onBack = { onSubMenuChange(OverflowSubMenu.ROOT) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.auth_mode_none,
                    selected = authMode == AuthMode.NONE,
                    onClick = { onSelectAuthMode(AuthMode.NONE) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.auth_mode_app_launch,
                    selected = authMode == AuthMode.APP_LAUNCH,
                    onClick = { onSelectAuthMode(AuthMode.APP_LAUNCH) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.auth_mode_token_encrypted,
                    selected = authMode == AuthMode.TOKEN_ENCRYPTED,
                    onClick = { onSelectAuthMode(AuthMode.TOKEN_ENCRYPTED) },
                )
            }

            OverflowSubMenu.COPY_TO_CLIPBOARD -> {
                SubMenuHeader(
                    titleRes = R.string.copy_to_clipboard,
                    onBack = { onSubMenuChange(OverflowSubMenu.ROOT) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.copy_to_clipboard_off,
                    selected = copyToClipboardMode == CopyToClipboardMode.OFF,
                    onClick = { onSelectCopyToClipboardMode(CopyToClipboardMode.OFF) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.copy_to_clipboard_on_reveal,
                    selected = copyToClipboardMode == CopyToClipboardMode.ON_REVEAL,
                    onClick = { onSelectCopyToClipboardMode(CopyToClipboardMode.ON_REVEAL) },
                )
                SubMenuRadioItem(
                    titleRes = R.string.copy_to_clipboard_tap_revealed,
                    selected = copyToClipboardMode == CopyToClipboardMode.TAP_REVEALED,
                    onClick = { onSelectCopyToClipboardMode(CopyToClipboardMode.TAP_REVEALED) },
                )
            }
        }
    }
}

@Composable
private fun SubMenuHeader(
    @StringRes titleRes: Int,
    onBack: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Text(
                text = stringResource(titleRes),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        },
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.arrow_back_24px),
                contentDescription = stringResource(R.string.cancel_text),
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        onClick = onBack,
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun SubMenuRadioItem(
    @StringRes titleRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun TokenListScreenPreview() {
    val tokens = listOf(
        OtpTokenFactory.create(
            type = OtpTokenType.HOTP,
            issuer = "GitHub",
            label = "octocat@github.com",
            secret = "JBSWY3DPEHPK3PXP",
            initialCounter = 5L,
            categories = listOf("Work"),
        ).copy(id = 1L),
        OtpTokenFactory.create(
            type = OtpTokenType.TOTP,
            issuer = "Microsoft",
            label = "alice@microsoft.com",
            secret = "JBSWY3DPEHPK3PXP",
            categories = listOf("Personal"),
        ).copy(id = 2L),
    )
    FreeOtpTheme(themeMode = ThemeMode.LIGHT) {
        TokenListScreen(
            listState = MainViewModel.TokenListState(
                tokens = tokens,
                hasInstalledTokens = true,
                hasActiveFilterOrSearch = false,
                isAuthenticated = true,
            ),
            searchQuery = "",
            selectedCategory = "Work",
            availableCategories = listOf("Personal", "Work"),
            activeTokenCodes = emptyMap(),
            imageRefreshVersion = 0L,
            themeMode = ThemeMode.LIGHT,
            authMode = AuthMode.TOKEN_ENCRYPTED,
            copyToClipboardMode = CopyToClipboardMode.ON_REVEAL,
            snackbarHostState = remember { SnackbarHostState() },
            onSearchQueryChange = {},
            onSelectCategory = {},
            onTokenCardClick = {},
            onTokenCodeExpired = {},
            onCommitTokenReorder = {},
            onEditToken = {},
            onDeleteToken = {},
            onShareToOtherApps = {},
            onShareQrCode = {},
            onNavigateToScanQr = {},
            onNavigateToAddToken = {},
            onNavigateToAbout = {},
            onImportJson = {},
            onImportKeyUri = {},
            onImportTokenImages = {},
            onImportFreeOtpBackup = {},
            onImportAegisJson = {},
            onExportJson = {},
            onExportKeyUri = {},
            onExportTokenImages = {},
            onRequestSort = {},
            onSelectThemeMode = {},
            onSelectAuthMode = {},
            onSelectCopyToClipboardMode = {},
            onQuitAndLock = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun TokenListScreenFabExpandedPreview() {
    val tokens = listOf(
        OtpTokenFactory.create(
            type = OtpTokenType.HOTP,
            issuer = "GitHub",
            label = "octocat@github.com",
            secret = "JBSWY3DPEHPK3PXP",
            initialCounter = 5L,
            categories = listOf("Work"),
        ).copy(id = 1L),
        OtpTokenFactory.create(
            type = OtpTokenType.TOTP,
            issuer = "Microsoft",
            label = "alice@microsoft.com",
            secret = "JBSWY3DPEHPK3PXP",
            categories = listOf("Personal"),
        ).copy(id = 2L),
    )
    FreeOtpTheme(themeMode = ThemeMode.LIGHT) {
        TokenListScreen(
            listState = MainViewModel.TokenListState(
                tokens = tokens,
                hasInstalledTokens = true,
                hasActiveFilterOrSearch = false,
                isAuthenticated = true,
            ),
            searchQuery = "",
            selectedCategory = null,
            availableCategories = listOf("Personal", "Work"),
            activeTokenCodes = emptyMap(),
            imageRefreshVersion = 0L,
            themeMode = ThemeMode.LIGHT,
            authMode = AuthMode.TOKEN_ENCRYPTED,
            copyToClipboardMode = CopyToClipboardMode.ON_REVEAL,
            snackbarHostState = remember { SnackbarHostState() },
            onSearchQueryChange = {},
            onSelectCategory = {},
            onTokenCardClick = {},
            onTokenCodeExpired = {},
            onCommitTokenReorder = {},
            onEditToken = {},
            onDeleteToken = {},
            onShareToOtherApps = {},
            onShareQrCode = {},
            onNavigateToScanQr = {},
            onNavigateToAddToken = {},
            onNavigateToAbout = {},
            onImportJson = {},
            onImportKeyUri = {},
            onImportTokenImages = {},
            onImportFreeOtpBackup = {},
            onImportAegisJson = {},
            onExportJson = {},
            onExportKeyUri = {},
            onExportTokenImages = {},
            onRequestSort = {},
            onSelectThemeMode = {},
            onSelectAuthMode = {},
            onSelectCopyToClipboardMode = {},
            onQuitAndLock = {},
            initialFabMenuExpanded = true,
        )
    }
}
