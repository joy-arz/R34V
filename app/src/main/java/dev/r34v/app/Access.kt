package dev.r34v.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.jsoup.nodes.Element

@Composable
internal fun MemberField(
    title: String,
    value: String,
    secret: Boolean = false,
    multi: Boolean = false,
    onChange: (String) -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value,
        onChange,
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        label = { Text(title) },
        shape = Shape12,
        singleLine = !multi,
        minLines = if (multi) 3 else 1,
        keyboardOptions =
            KeyboardOptions(
                keyboardType =
                    when {
                        secret -> KeyboardType.Password
                        title.startsWith("Email") -> KeyboardType.Email
                        else -> KeyboardType.Text
                    }
            ),
        visualTransformation =
            if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon =
            if (secret) {
                {
                    Tool(
                        if (visible) icons.VisibilityOff else icons.Visibility,
                        if (visible) "Hide password" else "Show password",
                    ) {
                        visible = !visible
                    }
                }
            } else null,
    )
}

@Composable
internal fun MemberColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.widthIn(max = 680.dp)
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(18.dp, 6.dp, 18.dp, 28.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
internal fun SignInGate() {
    val v = LocalLibrary.current
    Section("Rule34Video")
    Label(
        "Sign in to use your online library and join discussions. Your device lists stay separate.",
        15,
        Muted,
    )
    Primary("Sign in") { v.go("Sign in") }
    Entry("Create account", icons.PersonAdd) { v.go("Create account") }
}

@Composable
internal fun Account() {
    val v = LocalLibrary.current
    var confirm by remember { mutableStateOf(false) }
    MemberColumn {
        if (!v.signedIn) SignInGate()
        else {
            Section("Rule34Video")
            Entry("My profile", icons.Person) { v.go("My profile") }
            Entry("Inbox", icons.MailOutline) { v.go("Inbox") }
            Entry("Activity", icons.NotificationsNone) { v.go("Activity") }
            Entry(
                "Tag review",
                androidx.compose.material.icons.Icons.AutoMirrored.Rounded.FactCheck,
            ) {
                v.go("Tag review")
            }
            Section("Account library")
            Entry("Favorites", icons.FavoriteBorder) { v.go("Favorites") }
            Entry("Watch later", icons.Schedule) { v.go("Watch later online") }
            Entry("My playlists", icons.LibraryMusic) { v.go("My playlists") }
            Entry("Website history", icons.History) { v.go("Website history") }
            Entry("My uploads", icons.VideoLibrary) { v.go("My uploads") }
            Entry("Subscriptions", icons.Subscriptions) { v.go("Subscriptions") }
        }
        HorizontalDivider(color = Panel)
        Entry("Announcements", icons.Campaign) { v.go("Announcements") }
        Entry("Community", icons.People, "Search members and view profiles") { v.go("Community") }
        Entry("Public playlists", icons.LibraryMusic) { v.go("Public playlists") }
        Entry("Browse & support", icons.Language) { v.go("Website") }
        Section("On this device")
        Entry("Settings", icons.Settings) { v.go("Settings") }
        Entry("Quick hide", icons.VisibilityOff) { v.hide() }
        if (v.signedIn) {
            if (confirm) {
                Label("Sign out on this device? Local lists and downloads will remain.", 15, Muted)
                Primary("Sign out now") { v.clearSession(expired = false) }
                Pill("Cancel") { confirm = false }
            } else Entry("Sign out", icons.Lock) { confirm = true }
        }
    }
}

@Composable
internal fun Access(screen: String) {
    val v = LocalLibrary.current
    val client = v.member
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var form by remember { mutableStateOf<Element?>(null) }
    var image by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var login by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var agree by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    var complete by remember { mutableStateOf(false) }
    val signin = screen == "Sign in"
    val create = screen == "Create account"
    val (path, action) = accessForms.getValue(screen)
    LaunchedEffect(attempt) {
        form = null
        image = null
        code = ""
        try {
            val f = client.page(site(path)).actionForm(action) ?: unsupported()
            val bytes = client.captcha(f)
            if (bytes != null)
                image =
                    withContext(Dispatchers.Default) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        if (bounds.outWidth !in 1..1500 || bounds.outHeight !in 1..1000)
                            unsupported()
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: unsupported()
                    }
            if (f.selectFirst("input[name=code]") != null && image == null) unsupported()
            form = f
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = sourceMessage(e)
        }
    }
    MemberColumn {
        if (complete) {
            Section("Check your email")
            Label(
                "Rule34Video accepted your request. Follow any confirmation instructions sent to your address.",
                15,
                Muted,
            )
            Primary("Sign in") { v.go("Sign in") }
            return@MemberColumn
        }
        Label(
            if (signin)
                "Sign in directly to Rule34Video. R34V encrypts your session on this device so you stay signed in. Your password is never saved."
            else if (create) "Use a valid email address to confirm your account."
            else "Enter the email address linked to your Rule34Video account.",
            15,
            Muted,
        )
        if (create) MemberField("Display name", name) { name = it }
        MemberField(if (signin) "Email or username" else "Email", login) { login = it }
        if (signin || create) MemberField("Password", password, secret = true) { password = it }
        image?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    it.asImageBitmap(),
                    "Verification image",
                    Modifier.height(72.dp).width(200.dp),
                )
                Tool(icons.Refresh, "New verification image") {
                    if (!busy) {
                        failure = ""
                        attempt++
                    }
                }
            }
            MemberField("Verification code", code) { code = it }
        }
        if (create) {
            Entry("Terms & privacy", icons.Description) { v.go("Terms & privacy") }
            SwitchRow("I am 18 or older and agree to the terms", agree) { agree = it }
        }
        if (failure.isNotEmpty()) {
            Label(failure, 15, Tint)
            Entry("Connection test", icons.Wifi) { v.go("Connection") }
        }
        val f = form
        if (f == null) {
            if (failure.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            else
                Pill("Reload form") {
                    failure = ""
                    attempt++
                }
        } else {
            val valid =
                login.isNotBlank() &&
                    (!(create || signin) || password.isNotEmpty()) &&
                    (!create || agree && name.isNotBlank()) &&
                    (image == null || code.isNotBlank())
            Button(
                enabled = !busy && valid,
                onClick = {
                    busy = true
                    failure = ""
                    val data = buildMap {
                        put(if (signin) "username" else "email", login.trim())
                        if (signin || create) put("pass", password)
                        if (create) {
                            put("display_name", name.trim())
                            put("username", login.trim())
                            put("rd_terms", "1")
                        }
                        if (image != null) put("code", code.trim())
                    }
                    password = ""
                    scope.launch {
                        try {
                            client.access(screen, f, data)
                            if (signin) {
                                while (v.stack.size > 1 && v.page.screen in accessForms) v.stack
                                    .removeAt(v.stack.lastIndex)
                                v.signedIn = true
                                v.homeFeed.reset(v.homeFeed.start, v.homeFeed.sort)
                                v.searchFeed.reset(v.searchFeed.start, v.searchFeed.sort)
                                v.resetDiscovery()
                                ctx.note("Signed in")
                            } else complete = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure =
                                if (e is SignedOut) "Sign-in couldn’t be verified."
                                else sourceMessage(e)
                            attempt++
                        } finally {
                            busy = false
                        }
                    }
                },
                shape = Shape12,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Paper),
            ) {
                Text(if (busy) "Sending…" else screen)
            }
        }
        if (signin) {
            Entry("Reset password", icons.LockReset) { v.go("Reset password") }
            Entry("Resend confirmation", icons.MailOutline) { v.go("Resend confirmation") }
            Entry("Create account", icons.PersonAdd) { v.go("Create account") }
        }
    }
}
