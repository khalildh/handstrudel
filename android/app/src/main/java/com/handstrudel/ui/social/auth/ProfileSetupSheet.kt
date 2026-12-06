package com.handstrudel.ui.social.auth
import com.handstrudel.ui.theme.IosSwitch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.AuthManager
import com.handstrudel.social.SocialConfig
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.invite.IntroducerCandidate
import com.handstrudel.social.model.Profile
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.invite.IntroducerEntry
import com.handstrudel.ui.social.openUrl
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * iOS `ProfileSetupView`: username + terms acceptance (required before posting), and, since
 * 1.0.2 (#113), "Did someone introduce you?" with an invite code or an @username.
 */
@Composable
fun ProfileSetupForm(auth: AuthManager) {
    val p = LocalStudioPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val invites = GrowthServices.current?.invites
    var username by rememberSaveable { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }
    var busy by rememberSaveable { mutableStateOf(false) }
    // Pre-filled from an invite link the app opened before sign-up.
    var inviteCode by rememberSaveable { mutableStateOf(invites?.pendingCode?.value ?: "") }
    var introducer by rememberSaveable(stateSaver = IntroducerSaver) { mutableStateOf<IntroducerCandidate?>(null) }
    var inviteError by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (username.isEmpty()) username = auth.profile.value?.username ?: "" }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("CHOOSE A USERNAME", color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = username, onValueChange = { username = Profile.normalizeUsername(it) },
            placeholder = { Text("username") }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("profile-username"),
        )
        Text("3–20 characters: lowercase letters, numbers and _", color = p.muted, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            val text = buildAnnotatedString {
                append("I agree to the ")
                pushStringAnnotation("url", SocialConfig.TERMS_URL)
                withStyle(SpanStyle(color = p.accent, textDecoration = TextDecoration.Underline)) { append("Terms") }
                pop()
                append(" and ")
                pushStringAnnotation("url", SocialConfig.GUIDELINES_URL)
                withStyle(SpanStyle(color = p.accent, textDecoration = TextDecoration.Underline)) { append("Community Guidelines") }
                pop()
                append(". No objectionable content or abusive behavior.")
            }
            @Suppress("DEPRECATION")
            ClickableText(
                text, style = androidx.compose.ui.text.TextStyle(color = p.ink, fontSize = 13.sp),
                modifier = Modifier.weight(1f),
            ) { offset ->
                text.getStringAnnotations("url", offset, offset).firstOrNull()?.let { openUrl(context, it.item) } ?: run { agreed = !agreed }
            }
            IosSwitch(checked = agreed, onCheckedChange = { agreed = it }, modifier = Modifier.testTag("profile-agree"), tint = p.accent)
        }
        if (invites != null) {
            IntroducerEntry(
                code = inviteCode,
                onCodeChange = { if (it != inviteCode) { inviteCode = it; inviteError = null } },
                picked = introducer,
                onPickedChange = { if (it != introducer) { introducer = it; inviteError = null } },
                error = inviteError,
                search = { invites.searchIntroducers(it) },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        ProfileActionButton(
            "Continue", primary = true, enabled = Profile.isValidUsername(username) && agreed && !busy,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("profile-continue"),
            onClick = {
                scope.launch {
                    busy = true
                    try {
                        // Who introduced this account is recorded before the profile is saved, since
                        // saving closes this screen. A rejected answer stays here to be fixed or cleared.
                        // When the save fails instead (name taken), Continue runs this again: the
                        // manager does not send an answer it already had accepted a second time.
                        val rejection = invites?.redeemAtSignUp(inviteCode, introducer)
                        if (rejection != null) inviteError = rejection else auth.completeProfile(username)
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }
}

/** Keeps the picked introducer across a configuration change (nothing is saved while none is picked). */
private val IntroducerSaver: Saver<IntroducerCandidate?, Any> = Saver(
    save = { picked -> introducerToSaved(picked) },
    restore = { saved -> introducerFromSaved(saved) },
)

/** The picked introducer as strings a saved-state bundle can hold; null while none is picked. */
internal fun introducerToSaved(picked: IntroducerCandidate?): ArrayList<String?>? =
    picked?.let { arrayListOf(it.id.toString(), it.username, it.displayName, it.avatarKey) }

/** The reverse of [introducerToSaved]; null for anything that is not a full id and username. */
internal fun introducerFromSaved(saved: Any?): IntroducerCandidate? {
    val fields = saved as? List<*> ?: return null
    val id = runCatching { UUID.fromString(fields.getOrNull(0) as? String) }.getOrNull() ?: return null
    val name = fields.getOrNull(1) as? String ?: return null
    return IntroducerCandidate(id, name, fields.getOrNull(2) as? String, fields.getOrNull(3) as? String)
}
