package fr.mirdyne.ondelle.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.mirdyne.ondelle.core.AssistantResponse
import fr.mirdyne.ondelle.core.ConsentState
import fr.mirdyne.ondelle.core.LoopState
import fr.mirdyne.ondelle.update.UpdateStatus

/**
 * Écran principal d'Ondelle (Compose Material 3, sans état interne).
 *
 * Tout l'état vient de l'appelant et toutes les actions remontent par les
 * callbacks : ce composable ne connaît ni le SDK de l'appareil, ni le moteur
 * vocal, ni le fournisseur d'assistant.
 *
 * Accessibilité : titres de section (`heading`), état annoncé en région
 * vivante polie, erreur en région vivante assertive, consentements en
 * interrupteurs étiquetés (titre + description), cibles tactiles d'au moins
 * 56 dp, aucune information portée par la couleur seule.
 *
 * @param state état courant de la boucle principale.
 * @param preview dernière image d'aperçu, ou `null` si aucun aperçu.
 * @param transcript transcription de la dernière question dictée (peut être vide).
 * @param response dernière réponse de l'assistant, ou `null`.
 * @param error message d'erreur lisible à afficher, ou `null`.
 * @param consent consentements séparés caméra / microphone / cloud.
 * @param onConsentChange appelé avec le nouvel état complet des consentements.
 * @param onConnect démarrer la connexion à l'appareil.
 * @param onPreview démarrer l'aperçu caméra.
 * @param onPhoto prendre une photo.
 * @param onAsk poser une question en push-to-talk (écoute puis réponse).
 * @param onStop tout arrêter (aperçu, écoute, lecture).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(
    state: LoopState,
    preview: Bitmap?,
    transcript: String,
    response: AssistantResponse?,
    error: String?,
    consent: ConsentState,
    onConsentChange: (ConsentState) -> Unit,
    onConnect: () -> Unit,
    onPreview: () -> Unit,
    onPhoto: () -> Unit,
    onAsk: () -> Unit,
    onStop: () -> Unit,
    currentVersion: String = "",
    updateStatus: UpdateStatus = UpdateStatus.Idle,
    onCheckUpdate: () -> Unit = {},
    onOpenUpdate: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val busy = state == LoopState.REGISTERING ||
        state == LoopState.LISTENING ||
        state == LoopState.THINKING ||
        state == LoopState.SPEAKING

    val canConnect = state == LoopState.IDLE || state == LoopState.ERROR
    val canPreview = consent.camera && !busy && state != LoopState.PREVIEW
    val canPhoto = consent.camera &&
        (state == LoopState.PREVIEW || state == LoopState.CONNECTED)
    val canAsk = consent.microphone && !busy && state != LoopState.REGISTERING
    val canStop = state != LoopState.IDLE

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Ondelle",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Démonstration locale — réponses simulées",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                StateSection(state = state, busy = busy)

                if (!error.isNullOrBlank()) {
                    ErrorSection(error = error)
                }

                PreviewSection(preview = preview)

                ActionsSection(
                    canConnect = canConnect,
                    canPreview = canPreview,
                    canPhoto = canPhoto,
                    canAsk = canAsk,
                    canStop = canStop,
                    consent = consent,
                    state = state,
                    onConnect = onConnect,
                    onPreview = onPreview,
                    onPhoto = onPhoto,
                    onAsk = onAsk,
                    onStop = onStop,
                )

                UpdateSection(
                    currentVersion = currentVersion,
                    status = updateStatus,
                    onCheckUpdate = onCheckUpdate,
                    onOpenUpdate = onOpenUpdate,
                )

                ConsentSection(
                    consent = consent,
                    onConsentChange = onConsentChange,
                )

                TranscriptSection(transcript = transcript)

                ResponseSection(response = response)

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Sections
// ---------------------------------------------------------------------------

@Composable
private fun StateSection(state: LoopState, busy: Boolean) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionTitle(text = "État")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(24.dp)
                            .semantics { contentDescription = "Traitement en cours" },
                    )
                }
                Text(
                    text = stateLabel(state),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = "État : ${stateLabel(state)}"
                    },
                )
            }
            Text(
                text = stateDescription(state),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ErrorSection(error: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Assertive
                    contentDescription = "Erreur : $error"
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Erreur",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = error,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Composable
private fun PreviewSection(preview: Bitmap?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(text = "Aperçu")
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (preview != null) {
                val imageBitmap = remember(preview) { preview.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "Aperçu en direct de la caméra connectée",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    text = "Aucun aperçu pour le moment.\nAutorisez la caméra, puis touchez « Aperçu ».",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(24.dp)
                        .semantics {
                            contentDescription =
                                "Aucun aperçu pour le moment. Autorisez la caméra, " +
                                    "puis touchez le bouton Aperçu."
                        },
                )
            }
        }
    }
}

@Composable
private fun ActionsSection(
    canConnect: Boolean,
    canPreview: Boolean,
    canPhoto: Boolean,
    canAsk: Boolean,
    canStop: Boolean,
    consent: ConsentState,
    state: LoopState,
    onConnect: () -> Unit,
    onPreview: () -> Unit,
    onPhoto: () -> Unit,
    onAsk: () -> Unit,
    onStop: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(text = "Actions")

        Button(
            onClick = onConnect,
            enabled = canConnect,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .semantics { contentDescription = "Connecter l'appareil" },
        ) {
            Text(text = "Connecter", style = MaterialTheme.typography.titleMedium)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilledTonalButton(
                onClick = onPreview,
                enabled = canPreview,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .semantics { contentDescription = "Démarrer l'aperçu caméra" },
            ) {
                Text(text = "Aperçu", style = MaterialTheme.typography.titleMedium)
            }
            FilledTonalButton(
                onClick = onPhoto,
                enabled = canPhoto,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .semantics { contentDescription = "Prendre une photo" },
            ) {
                Text(text = "Photo", style = MaterialTheme.typography.titleMedium)
            }
        }

        Button(
            onClick = onAsk,
            enabled = canAsk,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .semantics {
                    contentDescription =
                        "Poser une question : touchez, puis parlez après le signal"
                },
        ) {
            Text(
                text = "Poser une question",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }

        OutlinedButton(
            onClick = onStop,
            enabled = canStop,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .semantics {
                    contentDescription = "Tout arrêter : aperçu, écoute et lecture"
                },
        ) {
            Text(text = "Arrêter", style = MaterialTheme.typography.titleMedium)
        }

        val hint = actionsHint(consent = consent, state = state)
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConsentSection(
    consent: ConsentState,
    onConsentChange: (ConsentState) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SectionTitle(text = "Consentements")
                Text(
                    text = "Chaque autorisation est séparée et peut être retirée " +
                        "à tout moment. Rien n'est activé par défaut.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            ConsentRow(
                title = "Caméra",
                description = "Permet l'aperçu et la prise de photo depuis " +
                    "l'appareil connecté.",
                checked = consent.camera,
                enabled = true,
                onCheckedChange = { checked ->
                    onConsentChange(consent.copy(camera = checked))
                },
            )
            ConsentRow(
                title = "Microphone",
                description = "Permet de dicter votre question. L'écoute ne " +
                    "démarre qu'après un appui sur « Poser une question ».",
                checked = consent.microphone,
                enabled = true,
                onCheckedChange = { checked ->
                    onConsentChange(consent.copy(microphone = checked))
                },
            )
            ConsentRow(
                title = "Service cloud",
                description = "Indisponible dans cette démonstration : aucune " +
                    "donnée n'est envoyée vers un service cloud, les réponses " +
                    "sont simulées localement.",
                checked = consent.cloud,
                enabled = false,
                onCheckedChange = { /* Désactivé : démonstration locale uniquement. */ },
            )
        }
    }
}

@Composable
private fun ConsentRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = "$title. $description"
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // L'interrupteur est décoratif ici : toute la ligne est la cible,
        // avec le rôle Switch et l'état porté par `toggleable`.
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

@Composable
private fun TranscriptSection(transcript: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionTitle(text = "Votre question")
            if (transcript.isBlank()) {
                Text(
                    text = "Aucune transcription pour le moment.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                SelectionContainer {
                    Text(
                        text = transcript,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.semantics {
                            contentDescription = "Question transcrite : $transcript"
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ResponseSection(response: AssistantResponse?) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionTitle(text = "Réponse")
            when {
                response == null -> {
                    Text(
                        text = "Aucune réponse pour le moment.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    if (response.simulated) {
                        SimulatedBadge()
                    }
                    SelectionContainer {
                        Text(
                            text = response.text,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = if (response.simulated) {
                                    "Réponse simulée : ${response.text}"
                                } else {
                                    "Réponse : ${response.text}"
                                }
                            },
                        )
                    }
                    if (response.simulated) {
                        Text(
                            text = "Cette réponse est générée localement à titre " +
                                "de démonstration, sans service d'assistant réel.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SimulatedBadge() {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(percent = 50),
        modifier = Modifier.semantics {
            contentDescription =
                "Réponse simulée, générée localement sans service d'assistant réel"
        },
    ) {
        Text(
            text = "Réponse simulée",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
}

// ---------------------------------------------------------------------------
// Libellés
// ---------------------------------------------------------------------------

private fun stateLabel(state: LoopState): String = when (state) {
    LoopState.IDLE -> "Prêt"
    LoopState.REGISTERING -> "Connexion en cours…"
    LoopState.CONNECTED -> "Appareil connecté"
    LoopState.PREVIEW -> "Aperçu en cours"
    LoopState.LISTENING -> "J'écoute…"
    LoopState.THINKING -> "Je réfléchis…"
    LoopState.SPEAKING -> "Je réponds…"
    LoopState.ERROR -> "Une erreur est survenue"
}

private fun stateDescription(state: LoopState): String = when (state) {
    LoopState.IDLE ->
        "Connectez l'appareil, ou posez directement une question si le " +
            "microphone est autorisé."
    LoopState.REGISTERING ->
        "Validez l'autorisation sur l'appareil connecté, puis revenez ici."
    LoopState.CONNECTED ->
        "Vous pouvez démarrer l'aperçu, prendre une photo ou poser une question."
    LoopState.PREVIEW ->
        "L'image de la caméra connectée s'affiche ci-dessous."
    LoopState.LISTENING ->
        "Parlez maintenant. Touchez « Arrêter » pour interrompre l'écoute."
    LoopState.THINKING ->
        "Votre question est en cours de traitement."
    LoopState.SPEAKING ->
        "La réponse est lue à voix haute. Touchez « Arrêter » pour l'interrompre."
    LoopState.ERROR ->
        "Lisez le message d'erreur, puis réessayez ou touchez « Arrêter »."
}

private fun actionsHint(consent: ConsentState, state: LoopState): String? = when {
    !consent.camera && !consent.microphone ->
        "Pour activer l'aperçu, la photo et la question vocale, accordez " +
            "les consentements caméra et microphone ci-dessous."
    !consent.camera ->
        "Accordez le consentement caméra ci-dessous pour activer l'aperçu " +
            "et la photo."
    !consent.microphone ->
        "Accordez le consentement microphone ci-dessous pour poser une " +
            "question à la voix."
    state == LoopState.IDLE ->
        "Connectez l'appareil pour l'aperçu et la photo ; la question " +
            "vocale fonctionne déjà."
    state == LoopState.PREVIEW ->
        "L'aperçu est déjà en cours ; vous pouvez prendre une photo ou " +
            "poser une question."
    else -> null
}

@Composable
private fun UpdateSection(
    currentVersion: String,
    status: UpdateStatus,
    onCheckUpdate: () -> Unit,
    onOpenUpdate: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionTitle(text = "Mise à jour")
            if (currentVersion.isNotBlank()) {
                Text("Version installée : $currentVersion")
            }
            when (status) {
                UpdateStatus.Idle -> Text("Vérifie si une nouvelle fonction est publiée.")
                UpdateStatus.Checking -> Text("Vérification en cours…")
                UpdateStatus.UpToDate -> Text("Ondelle est à jour.")
                is UpdateStatus.Failed -> Text(status.message)
                is UpdateStatus.Available -> {
                    Text(
                        "Nouvelle version ${status.release.versionName} disponible",
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (status.release.notes.isNotBlank()) {
                        Text(status.release.notes.take(500))
                    }
                    Button(onClick = onOpenUpdate, modifier = Modifier.fillMaxWidth()) {
                        Text("Voir et mettre à jour")
                    }
                    Text("Aucune installation sans ta confirmation.")
                }
            }
            OutlinedButton(
                onClick = onCheckUpdate,
                enabled = status != UpdateStatus.Checking,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Vérifier les mises à jour")
            }
        }
    }
}
