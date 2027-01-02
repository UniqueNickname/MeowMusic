package app.aether.ui.account

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.aether.AetherApp
import app.aether.core.designsystem.component.GlassPill
import app.aether.core.designsystem.component.Txt
import app.aether.core.designsystem.theme.Ink
import app.aether.core.designsystem.theme.Type
import app.aether.core.model.Outcome
import app.aether.core.model.SourceError
import kotlinx.coroutines.launch

class SignInActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val container = (application as AetherApp).container
        setContent {
            val scope = rememberCoroutineScope()
            var address by remember { mutableStateOf("") }
            var user by remember { mutableStateOf("") }
            var password by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<String?>(null) }
            Column(
                Modifier.fillMaxSize().background(Ink.Black).safeDrawingPadding().imePadding()
                    .verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Txt("MeowMusic", Type.Title)
                Txt("Enter the HTTPS address including any server base path.", Type.Meta, color = Ink.Grey)
                Field("Server URL", address, KeyboardType.Uri) { address = it }
                Field("Username", user, KeyboardType.Text) { user = it }
                Field("Password", password, KeyboardType.Password) { password = it }
                error?.let { Txt(it, Type.Body) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassPill(if (busy) "Connecting…" else "Sign in", lit = true, onClick = {
                        if (busy) return@GlassPill
                        if (address.isBlank() || user.isBlank() || password.isEmpty()) {
                            error = "Fill in all three fields."
                            return@GlassPill
                        }
                        busy = true
                        error = null
                        scope.launch {
                            when (val result = container.meow.login(address, user.trim(), password)) {
                                is Outcome.Ok -> {
                                    try {
                                        container.account.signIn(result.value.encode())
                                        container.catalog.clear()
                                        password = ""
                                        finish()
                                    } catch (_: Exception) {
                                        error = "Could not save the session in Android Keystore."
                                    }
                                }
                                is Outcome.Err -> error = when (result.error) {
                                    SourceError.AuthExpired -> "Incorrect username or password."
                                    SourceError.Network -> "Check the connection and server certificate."
                                    else -> "Check the HTTPS address, base path and MeowMusic API."
                                }
                            }
                            busy = false
                        }
                    })
                    GlassPill("Cancel", onClick = { finish() })
                }
            }
        }
    }

    companion object {
        fun intent(context: Context) = Intent(context, SignInActivity::class.java)
    }
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType, change: (String) -> Unit) {
    Column {
        Txt(label, Type.Meta, color = Ink.Grey)
        BasicTextField(
            value, change, singleLine = true,
            modifier = Modifier.fillMaxWidth().background(Ink.White.copy(alpha = 0.1f)).padding(14.dp),
            textStyle = Type.Body.copy(color = Ink.White),
            cursorBrush = SolidColor(Ink.White),
            keyboardOptions = KeyboardOptions(keyboardType = type),
            visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
        )
    }
}
