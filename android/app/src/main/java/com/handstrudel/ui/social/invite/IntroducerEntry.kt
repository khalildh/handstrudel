package com.handstrudel.ui.social.invite

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.HowToReg
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.invite.IntroducerCandidate
import com.handstrudel.social.invite.IntroducerMode
import com.handstrudel.social.invite.InviteCode
import com.handstrudel.social.invite.InviteText
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.delay

/**
 * iOS `IntroducerEntry` (`Social/InviteRewards.swift`): "Did someone introduce you?" during
 * username setup (1.0.2 #113). Owner: growth. Two ways to answer:
 * - an invite code, pre-filled from an invite link the app opened, or typed, or pasted with
 *   the paste button (the clipboard is read only when it is tapped, never silently);
 * - their @username, for in-person intros.
 * Both go through the same server rules. Skipping it is fine; that intro just isn't counted.
 *
 * The caller owns [code] and [picked] (iOS bindings); [search] is
 * `InviteManager.searchIntroducers`.
 */
@Composable
fun IntroducerEntry(
    code: String,
    onCodeChange: (String) -> Unit,
    picked: IntroducerCandidate?,
    onPickedChange: (IntroducerCandidate?) -> Unit,
    error: String?,
    search: suspend (String) -> List<IntroducerCandidate>,
    modifier: Modifier = Modifier,
) {
    val p = LocalStudioPalette.current
    // Once open (including via a pre-filled code), stay open while the field is edited or cleared.
    var expanded by rememberSaveable { mutableStateOf(code.isNotEmpty() || picked != null) }
    var mode by rememberSaveable { mutableStateOf(if (picked != null) IntroducerMode.USERNAME else IntroducerMode.CODE) }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<IntroducerCandidate>>(emptyList()) }
    val isOpen = IntroducerMode.isOpen(expanded, code, picked)

    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (isOpen) {
            Text(InviteText.ENTRY_HEADER.uppercase(), color = p.muted, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp))
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.surface)) {
            if (isOpen) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    SegmentedPicker(
                        options = IntroducerMode.entries, selected = mode, title = { it.title },
                        onSelect = { newMode ->
                            if (newMode != mode) {
                                mode = newMode
                                expanded = true // keep the section open while switching, even after clearing the code
                                if (newMode == IntroducerMode.CODE) onPickedChange(null) else onCodeChange("")
                            }
                        },
                        modifier = Modifier.testTag("introducer-mode"),
                    )
                }
                RowDivider()
                when (mode) {
                    IntroducerMode.CODE -> CodeRow(code, onCodeChange)
                    IntroducerMode.USERNAME -> if (picked != null) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp).testTag("introducer-picked"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.HowToReg, null, tint = p.accent, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("@${picked.username}", color = p.ink, fontSize = 17.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { onPickedChange(null); query = "" }) { Text(InviteText.CHANGE, color = p.accent, fontSize = 17.sp) }
                        }
                    } else {
                        val currentSearch by rememberUpdatedState(search)
                        LaunchedEffect(query) {
                            delay(SEARCH_DEBOUNCE_MILLIS)
                            results = currentSearch(query)
                        }
                        FieldRow(
                            value = query, onChange = { query = it }, placeholder = InviteText.SEARCH_PLACEHOLDER,
                            keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
                            modifier = Modifier.testTag("introducer-search"),
                        )
                        for (person in results) {
                            RowDivider()
                            Column(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .clickable { onPickedChange(person); results = emptyList() }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
                            ) {
                                Text("@${person.username}", color = p.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                val name = person.displayName
                                if (!name.isNullOrEmpty()) Text(name, color = p.muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            } else {
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { expanded = true }.padding(horizontal = 16.dp).testTag("invite-code-toggle"),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(InviteText.ENTRY_TOGGLE, color = p.accent, fontSize = 17.sp)
                }
            }
        }
        if (error != null) {
            Text(error, color = p.recording, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp).testTag("invite-error"))
        } else if (isOpen) {
            Text(InviteText.ENTRY_FOOTER, color = p.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}

private const val SEARCH_DEBOUNCE_MILLIS = 300L

@Composable
private fun CodeRow(code: String, onCodeChange: (String) -> Unit) {
    val p = LocalStudioPalette.current
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FieldRow(
            value = code, onChange = { onCodeChange(InviteCode.sanitizeTyping(it)) }, placeholder = InviteText.CODE_PLACEHOLDER,
            keyboard = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done,
            ),
            modifier = Modifier.weight(1f).testTag("invite-code-field"),
            monospace = true,
        )
        // iOS `PasteButton`: only a full, valid code is taken from the clipboard.
        IconButton(
            onClick = { InviteCode.normalize(clipboard.getText()?.text)?.let(onCodeChange) },
            modifier = Modifier.testTag("invite-code-paste"),
        ) {
            Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste", tint = p.accent, modifier = Modifier.size(20.dp))
        }
    }
}

/** A plain text row of the grouped card (the same look as the email sign-in rows). */
@Composable
private fun FieldRow(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardOptions,
    modifier: Modifier = Modifier,
    monospace: Boolean = false,
) {
    val p = LocalStudioPalette.current
    val family = if (monospace) FontFamily.Monospace else null
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = true, keyboardOptions = keyboard,
        textStyle = TextStyle(color = p.ink, fontSize = 17.sp, fontFamily = family), cursorBrush = SolidColor(p.accent),
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, color = p.muted.copy(alpha = 0.7f), fontSize = 17.sp, fontFamily = family)
                inner()
            }
        },
    )
}

@Composable
private fun RowDivider() {
    HorizontalDivider(Modifier.padding(start = 16.dp), color = LocalStudioPalette.current.border)
}
