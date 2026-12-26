package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.components.NexPilotCursorMascot
import com.example.ui.theme.AccentCyan
import com.example.ui.theme.CoolSilver
import com.example.ui.theme.CrispWhite
import com.example.ui.theme.InterFont
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.OledBlack
import com.example.ui.theme.PlusJakartaSans
import com.example.ui.theme.PureWhite
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Exact copy-paste visual match to Screenshot 3:
 * Compact exact 3D mascot with violet-cyan glow -> "Sign in to NexPilot" -> "Control your phone with AI"
 * -> #141720 Email card -> #141720 Password card -> white "Sign In" pill
 * -> "or" divider -> #131720 outlined "Continue with Google" pill -> "Don't have an account? Sign up"
 */
@Composable
fun LoginScreen(
    isLoading: Boolean,
    feedbackMessage: String?,
    onEmailSignInSubmit: (String, String) -> Unit,
    onEmailSignUpSubmit: (String, String) -> Unit,
    onGoogleSignInClick: () -> Unit,
    onAppleSignInClick: () -> Unit,
    onGuestClick: () -> Unit,
    onEmailActionMessage: (String) -> Unit,
) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var isSignUpMode by rememberSaveable { mutableStateOf(false) }

    val invalidEmailMsg = stringResource(R.string.error_invalid_email)
    val emptyPasswordMsg = stringResource(R.string.error_empty_password)
    val shortPasswordMsg = stringResource(R.string.error_short_password)

    val easeOut = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val cursorProgress = remember { Animatable(0f) }
    val itemProgress = remember { List(10) { Animatable(0f) } }

    LaunchedEffect(Unit) {
        cursorProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 680, easing = easeOut),
        )
        delay(90L)
        itemProgress.forEachIndexed { index, anim ->
            launch {
                delay(index * 95L)
                anim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 360, easing = easeOut),
                )
            }
        }
    }

    fun Modifier.stepReveal(progress: Float, travelDp: Float = 16f): Modifier = this.graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * travelDp.dp.toPx()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 26.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            NexPilotCursorMascot(
                modifier = Modifier
                    .size(218.dp)
                    .graphicsLayer {
                        val p = cursorProgress.value
                        alpha = p
                        translationY = (1f - p) * (-110.dp.toPx())
                    },
                glowIntensity = 1.0f,
                contentDescription = stringResource(R.string.cd_cursor_mascot),
            )

            Spacer(modifier = Modifier.height(4.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.stepReveal(itemProgress[0].value),
            ) {
                Text(
                    text = stringResource(
                        if (isSignUpMode) R.string.signup_heading else R.string.login_heading
                    ),
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.Bold,
                    fontSize = 31.5.sp,
                    letterSpacing = (-0.7).sp,
                    color = PureWhite,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.login_subtitle),
                    fontFamily = InterFont,
                    fontSize = 16.sp,
                    color = Color(0xFF98A3B8),
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Clean Sign In / Sign Up pill toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .background(Color(0xFF10131C), RoundedCornerShape(24.dp))
                        .border(1.dp, Color(0xFF283042), RoundedCornerShape(24.dp))
                        .padding(4.dp),
                ) {
                    val signInSelected = !isSignUpMode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .background(
                                if (signInSelected) Color(0xFF222938) else Color.Transparent,
                                RoundedCornerShape(20.dp),
                            )
                            .clickable(enabled = !isLoading) {
                                isSignUpMode = false
                                onEmailActionMessage("")
                            }
                            .testTag("mode_sign_in_tab"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.btn_sign_in),
                            fontFamily = PlusJakartaSans,
                            fontWeight = if (signInSelected) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 14.sp,
                            color = if (signInSelected) PureWhite else MutedSlate,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .background(
                                if (isSignUpMode) Color(0xFF222938) else Color.Transparent,
                                RoundedCornerShape(20.dp),
                            )
                            .clickable(enabled = !isLoading) {
                                isSignUpMode = true
                                onEmailActionMessage("")
                            }
                            .testTag("mode_sign_up_tab"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.btn_sign_up),
                            fontFamily = PlusJakartaSans,
                            fontWeight = if (isSignUpMode) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 14.sp,
                            color = if (isSignUpMode) PureWhite else MutedSlate,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            DarkGlassFieldCard(
                label = stringResource(R.string.label_email),
                value = email,
                onValueChange = { email = it },
                placeholder = stringResource(R.string.placeholder_email),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Email,
                        contentDescription = stringResource(R.string.cd_email_icon),
                        tint = Color(0xFF8C94A6),
                        modifier = Modifier.size(22.dp),
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier
                    .fillMaxWidth()
                    .stepReveal(itemProgress[1].value)
                    .testTag("email_input"),
            )

            Spacer(modifier = Modifier.height(14.dp))

            DarkGlassFieldCard(
                label = stringResource(R.string.label_password),
                value = password,
                onValueChange = { password = it },
                placeholder = stringResource(R.string.placeholder_password),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = stringResource(R.string.cd_password_icon),
                        tint = Color(0xFF8C94A6),
                        modifier = Modifier.size(22.dp),
                    )
                },
                visualTransformation = if (passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingContent = {
                    IconButton(
                        onClick = { passwordVisible = !passwordVisible },
                        modifier = Modifier.testTag("toggle_password_button"),
                    ) {
                        Icon(
                            imageVector = if (passwordVisible) {
                                Icons.Outlined.VisibilityOff
                            } else {
                                Icons.Outlined.Visibility
                            },
                            contentDescription = stringResource(R.string.cd_toggle_password),
                            tint = Color(0xFF8C94A6),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .stepReveal(itemProgress[2].value)
                    .testTag("password_input"),
            )

            Spacer(modifier = Modifier.height(22.dp))

            Button(
                onClick = {
                    val trimmedEmail = email.trim()
                    when {
                        trimmedEmail.isBlank() || !trimmedEmail.contains("@") || !trimmedEmail.contains(".") ->
                            onEmailActionMessage(invalidEmailMsg)

                        password.isBlank() ->
                            onEmailActionMessage(emptyPasswordMsg)

                        isSignUpMode && password.length < 6 ->
                            onEmailActionMessage(shortPasswordMsg)

                        isSignUpMode ->
                            onEmailSignUpSubmit(trimmedEmail, password)

                        else ->
                            onEmailSignInSubmit(trimmedEmail, password)
                    }
                },
                enabled = !isLoading,
                shape = RoundedCornerShape(32.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PureWhite,
                    contentColor = OledBlack,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(55.dp)
                    .stepReveal(itemProgress[3].value)
                    .testTag("email_sign_in_button"),
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = OledBlack,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Text(
                        text = stringResource(
                            if (isSignUpMode) R.string.btn_sign_up else R.string.btn_sign_in
                        ),
                        fontFamily = PlusJakartaSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.5.sp,
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .stepReveal(itemProgress[4].value, travelDp = 10f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HorizontalDivider(
                    modifier = Modifier.weight(1f),
                    thickness = 1.dp,
                    color = Color(0xFF202533),
                )
                Text(
                    text = stringResource(R.string.label_or),
                    fontFamily = InterFont,
                    fontSize = 14.sp,
                    color = MutedSlate,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                HorizontalDivider(
                    modifier = Modifier.weight(1f),
                    thickness = 1.dp,
                    color = Color(0xFF202533),
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            OutlinedButton(
                onClick = onGoogleSignInClick,
                enabled = !isLoading,
                shape = RoundedCornerShape(32.dp),
                border = BorderStroke(1.2.dp, Color(0xFF565E70)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color(0xFF131720),
                    contentColor = CrispWhite,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(55.dp)
                    .stepReveal(itemProgress[5].value)
                    .testTag("google_sign_in_button"),
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = PureWhite,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    GoogleGLogo(modifier = Modifier.size(21.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.btn_continue_google),
                        fontFamily = PlusJakartaSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        color = PureWhite,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedButton(
                onClick = onAppleSignInClick,
                enabled = !isLoading,
                shape = RoundedCornerShape(32.dp),
                border = BorderStroke(1.2.dp, Color(0xFF565E70)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color(0xFF131720),
                    contentColor = CrispWhite,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(55.dp)
                    .stepReveal(itemProgress[6].value)
                    .testTag("apple_sign_in_button"),
            ) {
                AppleLogo(modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.btn_continue_apple),
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    color = PureWhite,
                )
            }

            AnimatedVisibility(visible = !feedbackMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF141822),
                    border = BorderStroke(1.dp, Color(0xFF2D3548)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                ) {
                    Text(
                        text = feedbackMessage.orEmpty(),
                        fontFamily = InterFont,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = AccentCyan,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .stepReveal(itemProgress[7].value, travelDp = 12f)
                    .clickable(enabled = !isLoading) {
                        isSignUpMode = !isSignUpMode
                        onEmailActionMessage("")
                    }
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .testTag("sign_up_link"),
            ) {
                Text(
                    text = if (isSignUpMode) "Already have an account? " else "Don't have an account? ",
                    fontFamily = InterFont,
                    fontSize = 14.5.sp,
                    color = CoolSilver,
                )
                Text(
                    text = if (isSignUpMode) "Sign in" else "Sign up",
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.5.sp,
                    color = PureWhite,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Temporary compact Guest button for testing (easily removable later)
            OutlinedButton(
                onClick = onGuestClick,
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, Color(0xFF2B3242)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color(0xFF0E121A),
                    contentColor = CoolSilver,
                ),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 24.dp,
                    vertical = 0.dp,
                ),
                modifier = Modifier
                    .height(48.dp)
                    .stepReveal(itemProgress[8].value, travelDp = 10f)
                    .testTag("guest_sign_in_button"),
            ) {
                Text(
                    text = stringResource(R.string.btn_guest),
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.5.sp,
                )
            }
        }
    }
}

@Composable
private fun DarkGlassFieldCard(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    leadingIcon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .height(66.dp)
            .background(Color(0xFF141720), RoundedCornerShape(16.dp))
            .border(1.dp, Color(0xFF333B4D), RoundedCornerShape(16.dp))
            .padding(start = 18.dp, end = if (trailingContent != null) 4.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingIcon()
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = label,
                fontFamily = InterFont,
                fontSize = 12.sp,
                color = Color(0xFF8C96AA),
            )
            Spacer(modifier = Modifier.height(2.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = InterFont,
                    fontSize = 15.5.sp,
                    color = PureWhite,
                ),
                cursorBrush = SolidColor(AccentCyan),
                keyboardOptions = keyboardOptions,
                visualTransformation = visualTransformation,
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            fontFamily = InterFont,
                            fontSize = 15.5.sp,
                            color = Color(0xFF7B8599),
                        )
                    }
                    innerTextField()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        trailingContent?.invoke()
    }
}

@Composable
private fun GoogleGLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.20f
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)

        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -35f,
            sweepAngle = 82f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 47f,
            sweepAngle = 92f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 139f,
            sweepAngle = 80f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = 219f,
            sweepAngle = 104f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.50f, size.height * 0.50f),
            end = Offset(size.width - inset * 0.35f, size.height * 0.50f),
            strokeWidth = strokeWidth * 0.92f,
            cap = StrokeCap.Butt,
        )
    }
}

@Composable
private fun AppleLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        // Leaf
        val leafPath = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.54f, h * 0.24f)
            cubicTo(w * 0.53f, h * 0.12f, w * 0.62f, h * 0.04f, w * 0.72f, h * 0.04f)
            cubicTo(w * 0.73f, h * 0.15f, w * 0.64f, h * 0.24f, w * 0.54f, h * 0.24f)
            close()
        }
        drawPath(path = leafPath, color = PureWhite)

        // Apple body silhouette with subtle right bite
        val bodyPath = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.86f, h * 0.66f)
            cubicTo(w * 0.82f, h * 0.76f, w * 0.77f, h * 0.86f, w * 0.71f, h * 0.93f)
            cubicTo(w * 0.66f, h * 0.98f, w * 0.61f, h * 0.98f, w * 0.55f, h * 0.95f)
            cubicTo(w * 0.51f, h * 0.93f, w * 0.47f, h * 0.93f, w * 0.43f, h * 0.95f)
            cubicTo(w * 0.37f, h * 0.98f, w * 0.32f, h * 0.97f, w * 0.27f, h * 0.92f)
            cubicTo(w * 0.16f, h * 0.79f, w * 0.10f, h * 0.59f, w * 0.15f, h * 0.43f)
            cubicTo(w * 0.19f, h * 0.32f, w * 0.29f, h * 0.26f, w * 0.39f, h * 0.26f)
            cubicTo(w * 0.45f, h * 0.26f, w * 0.49f, h * 0.30f, w * 0.53f, h * 0.30f)
            cubicTo(w * 0.57f, h * 0.30f, w * 0.62f, h * 0.26f, w * 0.69f, h * 0.26f)
            cubicTo(w * 0.76f, h * 0.26f, w * 0.82f, h * 0.30f, w * 0.85f, h * 0.36f)
            cubicTo(w * 0.76f, h * 0.42f, w * 0.75f, h * 0.55f, w * 0.86f, h * 0.66f)
            close()
        }
        drawPath(path = bodyPath, color = PureWhite)
    }
}
