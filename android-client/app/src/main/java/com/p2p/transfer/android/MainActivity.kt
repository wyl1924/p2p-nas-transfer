package com.p2p.transfer.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.widget.doAfterTextChanged
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.p2p.transfer.android.core.diagnostics.SignalProbeService
import com.p2p.transfer.android.core.diagnostics.SignalProbeSnapshot
import com.p2p.transfer.android.core.lan.LanDiscoveredPeer
import com.p2p.transfer.android.core.pairing.PairingDraftAdvisor
import com.p2p.transfer.android.core.pairing.PairingDraftInput
import com.p2p.transfer.android.core.pairing.PairingInviteResolver
import com.p2p.transfer.android.core.protocol.ProtocolFormats
import com.p2p.transfer.android.core.qr.QrCodeBitmapGenerator
import com.p2p.transfer.android.core.room.RoomConnectionSnapshot
import com.p2p.transfer.android.core.room.RoomController
import com.p2p.transfer.android.core.sharing.SharedImportItem
import com.p2p.transfer.android.core.sharing.SharedImportPayload
import com.p2p.transfer.android.core.sharing.SharedImportStore
import com.p2p.transfer.android.core.transfer.RemoteDirectoryEntrySnapshot
import com.p2p.transfer.android.core.transfer.ReceivedFileSummary
import com.p2p.transfer.android.core.transfer.OutgoingQueueItemSnapshot
import com.p2p.transfer.android.core.transfer.TransferProgressSnapshot
import com.p2p.transfer.android.core.transfer.TransferUtils
import java.io.IOException
import java.util.concurrent.Executors

private data class PickedFilePayload(
  val name: String,
  val mimeType: String,
  val relativePath: String,
  val buffer: ByteArray,
  val sourceUri: String,
)

class MainActivity : AppCompatActivity() {
  private lateinit var signalUrlInput: EditText
  private lateinit var roomCodeInput: EditText
  private lateinit var invitePayloadInput: EditText
  private lateinit var invitePreviewText: TextView
  private lateinit var pairingStatusText: TextView
  private lateinit var pairingSummaryText: TextView
  private lateinit var inviteQrImage: ImageView
  private lateinit var signalProbeSummaryText: TextView
  private lateinit var signalProbeDetailsText: TextView
  private lateinit var checkSignalButton: Button
  private lateinit var createRoomButton: Button
  private lateinit var joinRoomButton: Button
  private lateinit var pingRoomButton: Button
  private lateinit var disconnectRoomButton: Button
  private lateinit var startLanReceiverButton: Button
  private lateinit var stopLanReceiverButton: Button
  private lateinit var refreshLanPeersButton: Button
  private lateinit var lanReceiverStateText: TextView
  private lateinit var nearbyPeersSummaryText: TextView
  private lateinit var nearbyPeersContainer: LinearLayout
  private lateinit var importAllSharedButton: Button
  private lateinit var sharedImportSummaryText: TextView
  private lateinit var sharedImportContainer: LinearLayout
  private lateinit var browseRemoteShareButton: Button
  private lateinit var remoteShareUpButton: Button
  private lateinit var remoteShareSummaryText: TextView
  private lateinit var remoteShareContainer: LinearLayout
  private lateinit var selectFileButton: Button
  private lateinit var exportReceivedFileButton: Button
  private lateinit var roomRuntimeSummaryText: TextView
  private lateinit var roomRuntimeDetailsText: TextView
  private lateinit var outgoingTransferText: TextView
  private lateinit var outgoingQueueText: TextView
  private lateinit var incomingTransferText: TextView
  private lateinit var latestReceivedText: TextView
  private lateinit var roomLogText: TextView
  private val backgroundExecutor = Executors.newSingleThreadExecutor()
  private val sharedImportStore by lazy { SharedImportStore(applicationContext) }
  private var latestSignalProbe = SignalProbeSnapshot()
  private val roomLogLines = ArrayDeque<String>()
  private var pendingSharedImports: List<SharedImportItem> = emptyList()
  private lateinit var roomController: RoomController

  private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
    val contents = result.contents.orEmpty().trim()
    if (contents.isEmpty()) {
      updateStatus(getString(R.string.qr_scan_cancelled))
      return@registerForActivityResult
    }

    invitePayloadInput.setText(contents)
    applyInvitePayload(contents, getString(R.string.qr_scan_source_camera))
  }

  private val filePickerLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
    if (uris.isNullOrEmpty()) {
      updateStatus(getString(R.string.pick_file_cancelled))
      return@registerForActivityResult
    }

    sendPickedFiles(uris)
  }

  private val exportFileLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
    if (uri == null) {
      updateStatus(getString(R.string.export_file_cancelled))
      return@registerForActivityResult
    }

    exportLatestReceivedFile(uri)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_main)

    roomController = RoomController(
      context = applicationContext,
      listener = object : RoomController.Listener {
        override fun onStateChanged(snapshot: RoomConnectionSnapshot) {
          runOnUiThread {
            applyRoomSnapshot(snapshot)
          }
        }

        override fun onLog(message: String) {
          runOnUiThread {
            appendRoomLog(message)
          }
        }
      }
    )

    bindViews()
    bindActions()

    signalUrlInput.setText(getString(R.string.default_signal_url))
    invitePreviewText.text = getString(R.string.invite_preview_placeholder)
    signalProbeSummaryText.text = getString(R.string.signal_probe_summary_placeholder)
    signalProbeDetailsText.text = getString(R.string.signal_probe_details_placeholder)
    roomRuntimeSummaryText.text = getString(R.string.room_runtime_summary_placeholder)
    roomRuntimeDetailsText.text = getString(R.string.room_runtime_details_placeholder)
    lanReceiverStateText.text = getString(R.string.lan_receiver_placeholder)
    nearbyPeersSummaryText.text = getString(R.string.lan_peers_placeholder)
    outgoingTransferText.text = getString(R.string.transfer_outgoing_placeholder)
    outgoingQueueText.text = getString(R.string.transfer_outgoing_queue_placeholder)
    incomingTransferText.text = getString(R.string.transfer_incoming_placeholder)
    latestReceivedText.text = getString(R.string.latest_received_placeholder)
    roomLogText.text = getString(R.string.room_log_placeholder)
    reloadSharedImports()
    updateStatus(getString(R.string.android_qr_ready_hint))
    refreshPairingSummary()
    roomController.restorePersistedRuntimeState()
    applyRoomSnapshot(roomController.currentSnapshot())
    if (savedInstanceState == null) {
      handleExternalIntent(intent, getString(R.string.external_entry_source_cold_start))
    }
  }

  override fun onDestroy() {
    roomController.release()
    backgroundExecutor.shutdownNow()
    super.onDestroy()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleExternalIntent(intent, getString(R.string.external_entry_source_system))
  }

  private fun bindViews() {
    signalUrlInput = findViewById(R.id.signal_url_input)
    roomCodeInput = findViewById(R.id.room_code_input)
    invitePayloadInput = findViewById(R.id.invite_payload_input)
    invitePreviewText = findViewById(R.id.invite_preview_text)
    pairingStatusText = findViewById(R.id.pairing_status_text)
    pairingSummaryText = findViewById(R.id.pairing_summary_text)
    inviteQrImage = findViewById(R.id.invite_qr_image)
    signalProbeSummaryText = findViewById(R.id.signal_probe_summary_text)
    signalProbeDetailsText = findViewById(R.id.signal_probe_details_text)
    checkSignalButton = findViewById(R.id.check_signal_button)
    createRoomButton = findViewById(R.id.create_room_button)
    joinRoomButton = findViewById(R.id.join_room_button)
    pingRoomButton = findViewById(R.id.ping_room_button)
    disconnectRoomButton = findViewById(R.id.disconnect_room_button)
    startLanReceiverButton = findViewById(R.id.start_lan_receiver_button)
    stopLanReceiverButton = findViewById(R.id.stop_lan_receiver_button)
    refreshLanPeersButton = findViewById(R.id.refresh_lan_peers_button)
    lanReceiverStateText = findViewById(R.id.lan_receiver_state_text)
    nearbyPeersSummaryText = findViewById(R.id.nearby_peers_summary_text)
    nearbyPeersContainer = findViewById(R.id.nearby_peers_container)
    importAllSharedButton = findViewById(R.id.import_all_shared_button)
    sharedImportSummaryText = findViewById(R.id.shared_import_summary_text)
    sharedImportContainer = findViewById(R.id.shared_import_container)
    browseRemoteShareButton = findViewById(R.id.browse_remote_share_button)
    remoteShareUpButton = findViewById(R.id.remote_share_up_button)
    remoteShareSummaryText = findViewById(R.id.remote_share_summary_text)
    remoteShareContainer = findViewById(R.id.remote_share_container)
    selectFileButton = findViewById(R.id.select_file_button)
    exportReceivedFileButton = findViewById(R.id.export_received_file_button)
    roomRuntimeSummaryText = findViewById(R.id.room_runtime_summary_text)
    roomRuntimeDetailsText = findViewById(R.id.room_runtime_details_text)
    outgoingTransferText = findViewById(R.id.outgoing_transfer_text)
    outgoingQueueText = findViewById(R.id.outgoing_queue_text)
    incomingTransferText = findViewById(R.id.incoming_transfer_text)
    latestReceivedText = findViewById(R.id.latest_received_text)
    roomLogText = findViewById(R.id.room_log_text)
  }

  private fun bindActions() {
    findViewById<Button>(R.id.generate_qr_button).setOnClickListener {
      renderInviteQr()
    }
    findViewById<Button>(R.id.apply_invite_button).setOnClickListener {
      applyInvitePayload(invitePayloadInput.text?.toString(), getString(R.string.qr_scan_source_manual))
    }
    findViewById<Button>(R.id.scan_qr_button).setOnClickListener {
      launchQrScan()
    }
    checkSignalButton.setOnClickListener {
      checkSignalServer()
    }
    createRoomButton.setOnClickListener {
      createRoom()
    }
    joinRoomButton.setOnClickListener {
      joinRoom()
    }
    pingRoomButton.setOnClickListener {
      roomController.sendPing()
    }
    disconnectRoomButton.setOnClickListener {
      roomController.disconnect()
    }
    startLanReceiverButton.setOnClickListener {
      roomController.startLanReceiver(getDeviceName())
    }
    stopLanReceiverButton.setOnClickListener {
      roomController.stopLanReceiver()
    }
    refreshLanPeersButton.setOnClickListener {
      roomController.refreshLanPeers()
    }
    importAllSharedButton.setOnClickListener {
      importSharedItems(sharedImportStore.loadPendingItems())
    }
    browseRemoteShareButton.setOnClickListener {
      roomController.requestRemoteDirectory(roomController.currentSnapshot().remoteDirectoryPath)
    }
    remoteShareUpButton.setOnClickListener {
      val currentPath = ProtocolFormats.normalizeTransferRelativePath(
        roomController.currentSnapshot().remoteDirectoryPath,
        "",
      )
      if (currentPath.isBlank()) {
        return@setOnClickListener
      }
      val parentPath = currentPath.substringBeforeLast('/', "")
      roomController.requestRemoteDirectory(parentPath)
    }
    selectFileButton.setOnClickListener {
      openFilePicker()
    }
    exportReceivedFileButton.setOnClickListener {
      exportMostRecentFile()
    }
    signalUrlInput.doAfterTextChanged {
      refreshPairingSummary()
    }
    roomCodeInput.doAfterTextChanged {
      refreshPairingSummary()
    }
    invitePayloadInput.doAfterTextChanged {
      refreshPairingSummary()
    }
  }

  private fun renderInviteQr() {
    runPairingAction {
      val roomId = ProtocolFormats.normalizeRoomCode(roomCodeInput.text?.toString())
      require(ProtocolFormats.isValidRoomCode(roomId)) { getString(R.string.invalid_room_code_error) }

      val signalUrl = ProtocolFormats.normalizeSignalUrl(signalUrlInput.text?.toString())
      require(signalUrl.isNotBlank()) { getString(R.string.invalid_signal_url_error) }

      val payload = ProtocolFormats.createRoomInvitePayload(roomId = roomId, signalUrl = signalUrl)
      invitePayloadInput.setText(payload)
      invitePreviewText.text = payload
      inviteQrImage.setImageBitmap(QrCodeBitmapGenerator.render(payload))
      updateStatus(getString(R.string.qr_rendered_status, roomId))
      refreshPairingSummary()
    }
  }

  private fun applyInvitePayload(rawValue: String?, sourceLabel: String) {
    runPairingAction {
      val resolved = PairingInviteResolver.resolve(
        rawValue = rawValue,
        currentSignalUrl = signalUrlInput.text?.toString(),
      )
      require(ProtocolFormats.isValidRoomCode(resolved.roomId)) { getString(R.string.invalid_room_code_error) }
      require(resolved.signalUrl.isNotBlank()) { getString(R.string.invalid_signal_url_error) }

      signalUrlInput.setText(resolved.signalUrl)
      roomCodeInput.setText(resolved.roomId)

      val canonicalPayload = ProtocolFormats.createRoomInvitePayload(
        roomId = resolved.roomId,
        signalUrl = resolved.signalUrl,
      )

      invitePayloadInput.setText(canonicalPayload)
      invitePreviewText.text = canonicalPayload
      inviteQrImage.setImageBitmap(QrCodeBitmapGenerator.render(canonicalPayload))

      val modeLabel = if (resolved.inviteMode) {
        getString(R.string.qr_mode_invite)
      } else {
        getString(R.string.qr_mode_room_code)
      }
      updateStatus(
        getString(
          R.string.qr_applied_status,
          sourceLabel,
          resolved.roomId,
          modeLabel,
        ),
      )
      refreshPairingSummary()
    }
  }

  private fun checkSignalServer() {
    val signalUrl = signalUrlInput.text?.toString().orEmpty()
    checkSignalButton.isEnabled = false
    signalProbeSummaryText.text = getString(R.string.signal_probe_checking)
    signalProbeDetailsText.text = getString(R.string.signal_probe_details_loading)
    updateStatus(getString(R.string.signal_probe_checking))

    backgroundExecutor.execute {
      val snapshot = try {
        SignalProbeService.probe(signalUrl)
      } catch (error: Exception) {
        SignalProbeSnapshot(
          checkedAt = System.currentTimeMillis(),
          checkedSignalUrl = ProtocolFormats.normalizeSignalUrl(signalUrl),
          reachable = false,
          health = com.p2p.transfer.android.core.diagnostics.SignalProbeHealthStatus(
            ok = false,
            status = 0,
            error = error.message ?: getString(R.string.signal_probe_failed),
          ),
        )
      }

      runOnUiThread {
        latestSignalProbe = snapshot
        roomController.updateSignalProbe(snapshot)
        checkSignalButton.isEnabled = true
        applySignalProbeSnapshot(snapshot)
        updateStatus(
          if (snapshot.reachable) {
            getString(R.string.signal_probe_success)
          } else {
            getString(R.string.signal_probe_failed)
          }
        )
        refreshPairingSummary()
      }
    }
  }

  private fun createRoom() {
    val signalUrl = signalUrlInput.text?.toString().orEmpty()
    val deviceName = getDeviceName()
    roomController.createRoom(
      signalUrl = signalUrl,
      deviceName = deviceName,
    )
  }

  private fun joinRoom() {
    val joinInput = invitePayloadInput.text?.toString().orEmpty().ifBlank {
      roomCodeInput.text?.toString().orEmpty()
    }
    val signalUrl = signalUrlInput.text?.toString().orEmpty()
    val deviceName = getDeviceName()
    roomController.joinRoom(
      rawInput = joinInput,
      currentSignalUrl = signalUrl,
      deviceName = deviceName,
    )
  }

  private fun launchQrScan() {
    val options = ScanOptions().apply {
      setDesiredBarcodeFormats(ScanOptions.QR_CODE)
      setPrompt(getString(R.string.qr_scan_prompt))
      setBeepEnabled(false)
      setOrientationLocked(false)
    }

    updateStatus(getString(R.string.qr_scan_opening))
    qrScanLauncher.launch(options)
  }

  private fun runPairingAction(action: () -> Unit) {
    try {
      action()
    } catch (error: IllegalArgumentException) {
      showPairingError(error.message ?: getString(R.string.generic_pairing_error))
    } catch (error: IllegalStateException) {
      showPairingError(error.message ?: getString(R.string.generic_pairing_error))
    }
  }

  private fun showPairingError(message: String) {
    updateStatus(message)
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
  }

  private fun updateStatus(message: String) {
    pairingStatusText.text = message
  }

  private fun refreshPairingSummary() {
    val advice = PairingDraftAdvisor.analyze(
      PairingDraftInput(
        signalUrl = signalUrlInput.text?.toString().orEmpty(),
        roomId = roomCodeInput.text?.toString().orEmpty(),
        invitePayload = invitePayloadInput.text?.toString().orEmpty(),
        signalProbe = latestSignalProbe,
      )
    )

    val actionsText = if (advice.nextActions.isEmpty()) {
      ""
    } else {
      "\n\n" + advice.nextActions.joinToString(separator = "\n") { "• $it" }
    }
    pairingSummaryText.text = "${advice.title}\n${advice.summary}$actionsText"
  }

  private fun applyRoomSnapshot(snapshot: RoomConnectionSnapshot) {
    if (snapshot.activeRoomSignalUrl.isNotBlank() && signalUrlInput.text?.toString() != snapshot.activeRoomSignalUrl) {
      signalUrlInput.setText(snapshot.activeRoomSignalUrl)
    } else if (snapshot.signalUrl.isNotBlank() && signalUrlInput.text?.toString() != snapshot.signalUrl) {
      signalUrlInput.setText(snapshot.signalUrl)
    }

    if (snapshot.activeRoomCode.isNotBlank() && roomCodeInput.text?.toString() != snapshot.activeRoomCode) {
      roomCodeInput.setText(snapshot.activeRoomCode)
    }

    val canonicalInvitePayload = if (snapshot.activeRoomCode.isNotBlank() && snapshot.activeRoomSignalUrl.isNotBlank()) {
      ProtocolFormats.createRoomInvitePayload(
        roomId = snapshot.activeRoomCode,
        signalUrl = snapshot.activeRoomSignalUrl,
      )
    } else {
      ""
    }

    if (canonicalInvitePayload.isNotBlank()) {
      invitePreviewText.text = canonicalInvitePayload
      if (invitePayloadInput.text?.toString() != canonicalInvitePayload) {
        invitePayloadInput.setText(canonicalInvitePayload)
      }
      inviteQrImage.setImageBitmap(QrCodeBitmapGenerator.render(canonicalInvitePayload))
    }

    roomRuntimeSummaryText.text = buildRoomRuntimeSummary(snapshot)
    roomRuntimeDetailsText.text = buildRoomRuntimeDetails(snapshot)
    lanReceiverStateText.text = buildLanReceiverSummary(snapshot)
    nearbyPeersSummaryText.text = buildNearbyPeersSummary(snapshot.nearbyPeers)
    renderNearbyPeers(snapshot.nearbyPeers)
    renderSharedImports()
    remoteShareSummaryText.text = buildRemoteShareSummary(snapshot)
    renderRemoteDirectoryEntries(snapshot.remoteDirectoryEntries)
    outgoingTransferText.text = buildTransferSummary(
      snapshot.outgoingTransfer,
      getString(R.string.transfer_outgoing_placeholder),
    )
    outgoingQueueText.text = buildOutgoingQueueSummary(snapshot.outgoingQueue)
    incomingTransferText.text = buildTransferSummary(
      snapshot.incomingTransfer,
      getString(R.string.transfer_incoming_placeholder),
    )
    latestReceivedText.text = buildLatestReceivedSummary(snapshot.latestReceivedFile)
    startLanReceiverButton.isEnabled = !snapshot.lanReceiverState.active
    stopLanReceiverButton.isEnabled = snapshot.lanReceiverState.active
    refreshLanPeersButton.isEnabled = snapshot.lanReceiverState.active
    selectFileButton.isEnabled = snapshot.channelReady &&
      snapshot.secureChannelReady &&
      snapshot.outgoingTransfer?.status !in listOf("negotiating", "sending")
    exportReceivedFileButton.isEnabled = snapshot.latestReceivedFile != null
    importAllSharedButton.isEnabled = snapshot.channelReady &&
      snapshot.secureChannelReady &&
      pendingSharedImports.isNotEmpty()
    browseRemoteShareButton.isEnabled = snapshot.channelReady && snapshot.secureChannelReady && !snapshot.remoteDirectoryLoading
    remoteShareUpButton.isEnabled = snapshot.channelReady &&
      snapshot.secureChannelReady &&
      ProtocolFormats.normalizeTransferRelativePath(snapshot.remoteDirectoryPath, "").isNotBlank() &&
      !snapshot.remoteDirectoryLoading
  }

  private fun applySignalProbeSnapshot(snapshot: SignalProbeSnapshot) {
    signalProbeSummaryText.text = buildSignalProbeSummary(snapshot)
    signalProbeDetailsText.text = buildSignalProbeDetails(snapshot)
  }

  private fun buildSignalProbeSummary(snapshot: SignalProbeSnapshot): String {
    return when {
      snapshot.reachable && snapshot.iceConfig.ok -> {
        getString(
          R.string.signal_probe_summary_success,
          snapshot.version.version.ifBlank { "unknown" },
          snapshot.iceConfig.stunUrls.size,
        )
      }
      snapshot.reachable -> getString(R.string.signal_probe_summary_partial)
      snapshot.checkedAt > 0 -> getString(R.string.signal_probe_summary_failed)
      else -> getString(R.string.signal_probe_summary_placeholder)
    }
  }

  private fun buildSignalProbeDetails(snapshot: SignalProbeSnapshot): String {
    if (snapshot.checkedAt <= 0) {
      return getString(R.string.signal_probe_details_placeholder)
    }

    val healthText = if (snapshot.health.ok) {
      "${snapshot.health.statusText} (${snapshot.health.status})"
    } else {
      snapshot.health.error.ifBlank { "--" }
    }
    val versionText = if (snapshot.version.ok) {
      snapshot.version.version.ifBlank { "unknown" }
    } else {
      snapshot.version.error.ifBlank { "--" }
    }
    val iceConfigText = if (snapshot.iceConfig.ok) {
      snapshot.iceConfig.stunUrls.joinToString().ifBlank { "未返回 STUN 地址" }
    } else {
      snapshot.iceConfig.error.ifBlank { "--" }
    }

    return getString(
      R.string.signal_probe_details_template,
      snapshot.endpoints.health.ifBlank { "--" },
      healthText,
      snapshot.endpoints.version.ifBlank { "--" },
      versionText,
      snapshot.endpoints.iceConfig.ifBlank { "--" },
      iceConfigText,
    )
  }

  private fun buildRoomRuntimeSummary(snapshot: RoomConnectionSnapshot): String {
    return getString(
      R.string.room_runtime_summary_template,
      snapshot.feedbackTitle,
      snapshot.feedbackMessage,
    )
  }

  private fun buildRoomRuntimeDetails(snapshot: RoomConnectionSnapshot): String {
    val expiresAt = if (snapshot.activeRoomExpiresAt > 0) {
      java.text.DateFormat.getDateTimeInstance().format(java.util.Date(snapshot.activeRoomExpiresAt))
    } else {
      "--"
    }

    val stunSummary = snapshot.currentIceServers
      .flatMap { it.urls }
      .filter { it.isNotBlank() }
      .joinToString()
      .ifBlank { "--" }

    return getString(
      R.string.room_runtime_details_template,
      snapshot.signalUrl.ifBlank { "--" },
      snapshot.activeRoomCode.ifBlank { "--" },
      expiresAt,
      snapshot.signalingConnected.toString(),
      snapshot.connectionType,
      snapshot.connectionState,
      snapshot.iceState,
      snapshot.channelReady.toString(),
      snapshot.secureChannelReady.toString(),
      snapshot.connectionDiagnostics.route,
      snapshot.connectionDiagnostics.observedLocalCandidateTypes.joinToString().ifBlank { "--" },
      snapshot.connectionDiagnostics.observedRemoteCandidateTypes.joinToString().ifBlank { "--" },
      stunSummary,
      snapshot.feedbackHint,
    )
  }

  private fun buildLanReceiverSummary(snapshot: RoomConnectionSnapshot): String {
    if (!snapshot.lanReceiverState.active) {
      return getString(R.string.lan_receiver_placeholder)
    }

    val expiresAt = if (snapshot.lanReceiverState.expiresAt > 0) {
      java.text.DateFormat.getTimeInstance().format(java.util.Date(snapshot.lanReceiverState.expiresAt))
    } else {
      "--"
    }

    return getString(
      R.string.lan_receiver_active_template,
      snapshot.lanReceiverState.signalPort?.toString() ?: "--",
      snapshot.lanReceiverState.pairingCode,
      expiresAt,
    )
  }

  private fun buildNearbyPeersSummary(peers: List<LanDiscoveredPeer>): String {
    if (peers.isEmpty()) {
      return getString(R.string.lan_peers_placeholder)
    }

    return getString(R.string.lan_peers_summary_template, peers.size)
  }

  private fun renderNearbyPeers(peers: List<LanDiscoveredPeer>) {
    nearbyPeersContainer.removeAllViews()

    peers.forEach { peer ->
      val button = Button(this).apply {
        text = getString(
          R.string.lan_peer_button_template,
          peer.deviceName,
          peer.pairingCode,
          peer.address,
          peer.signalPort,
        )
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
          topMargin = 8
        }
        setOnClickListener {
          roomController.connectLanPeer(peer)
        }
      }
      nearbyPeersContainer.addView(button)
    }
  }

  private fun renderSharedImports() {
    sharedImportContainer.removeAllViews()
    sharedImportSummaryText.text = if (pendingSharedImports.isEmpty()) {
      getString(R.string.shared_import_summary_empty)
    } else {
      getString(
        R.string.shared_import_summary_template,
        pendingSharedImports.size,
        if (canSendFiles()) {
          getString(R.string.shared_import_summary_ready)
        } else {
          getString(R.string.shared_import_summary_waiting)
        },
      )
    }

    pendingSharedImports.forEach { item ->
      val button = Button(this).apply {
        text = getString(
          R.string.shared_import_item_button_template,
          ProtocolFormats.normalizeTransferRelativePath(item.relativePath, item.name),
          item.mimeType,
          item.name,
        )
        isAllCaps = false
        isEnabled = canSendFiles()
        layoutParams = LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
          topMargin = 8
        }
        setOnClickListener {
          importSharedItems(listOf(item))
        }
      }
      sharedImportContainer.addView(button)
    }

    importAllSharedButton.isEnabled = canSendFiles() && pendingSharedImports.isNotEmpty()
  }

  private fun buildRemoteShareSummary(snapshot: RoomConnectionSnapshot): String {
    if (!snapshot.channelReady || !snapshot.secureChannelReady) {
      return getString(R.string.remote_share_summary_placeholder)
    }

    val shareName = snapshot.remoteDirectoryShareName.ifBlank { "--" }
    val currentPath = ProtocolFormats.normalizeTransferRelativePath(snapshot.remoteDirectoryPath, "").ifBlank { "/" }
    val stateText = when {
      snapshot.remoteDirectoryLoading -> "正在请求远端目录列表..."
      snapshot.remoteDirectoryError.isNotBlank() -> snapshot.remoteDirectoryError
      snapshot.remotePullStatus.isNotBlank() -> snapshot.remotePullStatus
      snapshot.remoteDirectoryEntries.isNotEmpty() -> "已拿到 ${snapshot.remoteDirectoryEntries.size} 个条目"
      else -> getString(R.string.remote_share_entry_empty)
    }
    val lastUpdated = if (snapshot.remoteDirectoryLastUpdatedAt > 0) {
      java.text.DateFormat.getTimeInstance().format(java.util.Date(snapshot.remoteDirectoryLastUpdatedAt))
    } else {
      "--"
    }

    return getString(
      R.string.remote_share_summary_template,
      shareName,
      currentPath,
      stateText,
      lastUpdated,
    )
  }

  private fun renderRemoteDirectoryEntries(entries: List<RemoteDirectoryEntrySnapshot>) {
    remoteShareContainer.removeAllViews()

    if (entries.isEmpty()) {
      val emptyText = TextView(this).apply {
        text = getString(R.string.remote_share_entry_empty)
      }
      remoteShareContainer.addView(emptyText)
      return
    }

    entries.forEach { entry ->
      val button = Button(this).apply {
        val meta = if (entry.entryType == "directory") {
          getString(
            R.string.remote_share_entry_directory_meta,
            java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.modifiedAt)),
          )
        } else {
          getString(
            R.string.remote_share_entry_file_meta,
            TransferUtils.formatBytes(entry.size),
            entry.mimeType.ifBlank { "application/octet-stream" },
          )
        }
        text = getString(
          R.string.remote_share_entry_button_template,
          ProtocolFormats.normalizeTransferRelativePath(entry.relativePath, entry.name),
          meta,
        )
        isAllCaps = false
        isEnabled = canSendFiles()
        layoutParams = LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
          topMargin = 8
        }
        setOnClickListener {
          if (entry.entryType == "directory") {
            roomController.requestRemoteDirectory(entry.relativePath)
          } else {
            roomController.requestRemoteFile(entry.relativePath)
          }
        }
      }
      remoteShareContainer.addView(button)
    }
  }

  private fun buildTransferSummary(
    transfer: TransferProgressSnapshot?,
    placeholder: String,
  ): String {
    if (transfer == null) {
      return placeholder
    }

    val progressText = "${TransferUtils.formatBytes(transfer.transferredBytes)} / ${TransferUtils.formatBytes(transfer.size)}"
    val chunkText = if (transfer.totalChunks > 0) {
      "${transfer.currentChunk} / ${transfer.totalChunks}"
    } else {
      "--"
    }
    val speedText = TransferUtils.formatSpeed(transfer.speedBytesPerSecond)
    val etaText = TransferUtils.formatDuration(transfer.remainingSeconds)

    return getString(
      R.string.transfer_summary_template,
      formatTransferDirection(transfer.direction),
      formatTransferStatus(transfer.status),
      ProtocolFormats.normalizeTransferRelativePath(transfer.relativePath, transfer.name),
      progressText,
      chunkText,
      speedText,
      etaText,
      transfer.statusDetail.ifBlank { "--" },
      transfer.error.ifBlank { "--" },
    )
  }

  private fun buildOutgoingQueueSummary(queue: List<OutgoingQueueItemSnapshot>): String {
    if (queue.isEmpty()) {
      return getString(R.string.transfer_outgoing_queue_placeholder)
    }

    val items = queue.joinToString(separator = "\n") { item ->
      "• ${ProtocolFormats.normalizeTransferRelativePath(item.relativePath, item.name)} (${TransferUtils.formatBytes(item.size)})"
    }

    return getString(R.string.transfer_outgoing_queue_template, queue.size, items)
  }

  private fun formatTransferDirection(value: String): String {
    return when (value.lowercase()) {
      "outgoing" -> "发送"
      "incoming" -> "接收"
      else -> value
    }
  }

  private fun formatTransferStatus(value: String): String {
    return when (value.lowercase()) {
      "negotiating" -> "协商中"
      "sending" -> "发送中"
      "receiving" -> "接收中"
      "verifying" -> "校验中"
      "completed" -> "已完成"
      "failed" -> "失败"
      else -> value
    }
  }

  private fun buildLatestReceivedSummary(summary: ReceivedFileSummary?): String {
    if (summary == null) {
      return getString(R.string.latest_received_placeholder)
    }

    return getString(
      R.string.latest_received_template,
      ProtocolFormats.normalizeTransferRelativePath(summary.relativePath, summary.name),
      TransferUtils.formatBytes(summary.size),
      summary.sha256,
      summary.cachedPath.ifBlank { "--" },
    )
  }

  private fun appendRoomLog(message: String) {
    if (message.isBlank()) {
      return
    }

    val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
      .format(java.util.Date())
    roomLogLines.addLast("[$timestamp] $message")
    while (roomLogLines.size > 16) {
      roomLogLines.removeFirst()
    }
    roomLogText.text = roomLogLines.joinToString(separator = "\n")
  }

  private fun getDeviceName(): String {
    return "Android ${android.os.Build.MODEL.orEmpty().ifBlank { "Device" }}"
  }

  private fun openFilePicker() {
    val snapshot = roomController.currentSnapshot()
    if (!snapshot.channelReady || !snapshot.secureChannelReady) {
      showPairingError(getString(R.string.transfer_send_unavailable))
      return
    }

    filePickerLauncher.launch(arrayOf("*/*"))
  }

  private fun canSendFiles(): Boolean {
    val snapshot = roomController.currentSnapshot()
    return snapshot.channelReady && snapshot.secureChannelReady
  }

  private fun exportMostRecentFile() {
    if (!roomController.hasLatestReceivedFile()) {
      showPairingError(getString(R.string.latest_received_missing))
      return
    }

    exportFileLauncher.launch(
      roomController.latestReceivedFileName().ifBlank { "received-file.bin" }
    )
  }

  private fun sendPickedFiles(uris: List<Uri>) {
    selectFileButton.isEnabled = false
    updateStatus(getString(R.string.pick_file_loading))
    backgroundExecutor.execute {
      try {
        val files = uris.map { uri -> readPickedFile(uri) }
        files.forEach { file ->
          roomController.sendFile(
            name = file.name,
            mimeType = file.mimeType,
            buffer = file.buffer,
            relativePath = file.relativePath,
            sourceUri = file.sourceUri,
          )
        }
        runOnUiThread {
          val firstName = files.firstOrNull()?.name.orEmpty()
          updateStatus(getString(R.string.pick_file_ready_to_send, firstName))
          selectFileButton.isEnabled = true
        }
      } catch (error: Exception) {
        runOnUiThread {
          selectFileButton.isEnabled = roomController.currentSnapshot().channelReady &&
            roomController.currentSnapshot().secureChannelReady
          showPairingError(error.message ?: getString(R.string.pick_file_failed))
        }
      }
    }
  }

  private fun handleExternalIntent(intent: Intent?, sourceLabel: String) {
    if (intent == null) {
      return
    }

    if (handleExternalInviteIntent(intent, sourceLabel)) {
      return
    }

    when (intent.action) {
      Intent.ACTION_SEND,
      Intent.ACTION_SEND_MULTIPLE
      -> importSharedFilesFromIntent(intent, sourceLabel)
    }
  }

  private fun handleExternalInviteIntent(intent: Intent, sourceLabel: String): Boolean {
    val rawPayload = when (intent.action) {
      Intent.ACTION_VIEW -> intent.dataString
      Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
      else -> null
    }?.trim().orEmpty()

    if (rawPayload.isBlank()) {
      return false
    }

    val looksLikeInvite = rawPayload.startsWith("p2p://", ignoreCase = true) ||
      rawPayload.all(Char::isDigit)
    if (!looksLikeInvite) {
      return false
    }

    applyInvitePayload(rawPayload, sourceLabel)
    return true
  }

  private fun importSharedFilesFromIntent(intent: Intent, sourceLabel: String) {
    val uris = extractSharedUris(intent)
    if (uris.isEmpty()) {
      return
    }

    updateStatus(getString(R.string.shared_import_loading_external, uris.size, sourceLabel))
    backgroundExecutor.execute {
      try {
        val payloads = uris.map { uri -> readSharedImportPayload(uri) }
        val savedItems = sharedImportStore.saveImports(payloads)
        runOnUiThread {
          renderSharedImports()
          if (savedItems.isEmpty()) {
            showPairingError(getString(R.string.shared_import_failed))
            return@runOnUiThread
          }

          updateStatus(getString(R.string.shared_import_saved, savedItems.size, sourceLabel))
          if (canSendFiles()) {
            importSharedItems(savedItems)
          }
        }
      } catch (error: Exception) {
        runOnUiThread {
          showPairingError(error.message ?: getString(R.string.shared_import_failed))
        }
      }
    }
  }

  private fun extractSharedUris(intent: Intent): List<Uri> {
    val uris = LinkedHashSet<Uri>()

    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(uris::add)
    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.forEach(uris::add)
    val clipData = intent.clipData
    if (clipData != null) {
      for (index in 0 until clipData.itemCount) {
        clipData.getItemAt(index).uri?.let(uris::add)
      }
    }

    return uris.toList()
  }

  private fun importSharedItems(items: List<SharedImportItem>) {
    if (items.isEmpty()) {
      return
    }
    if (!canSendFiles()) {
      showPairingError(getString(R.string.shared_import_send_unavailable))
      return
    }

    importAllSharedButton.isEnabled = false
    updateStatus(getString(R.string.shared_import_queueing, items.size))
    backgroundExecutor.execute {
      val importedIds = mutableListOf<String>()
      val failures = mutableListOf<String>()

      items.forEach { item ->
        try {
          val buffer = item.cachedFile.readBytes()
          roomController.sendFile(
            name = item.name,
            mimeType = item.mimeType,
            buffer = buffer,
            relativePath = item.relativePath,
            sourceUri = item.cachedPath,
          )
          importedIds += item.id
        } catch (error: Exception) {
          failures += "${item.name}: ${error.message ?: getString(R.string.shared_import_failed)}"
        }
      }

      if (importedIds.isNotEmpty()) {
        sharedImportStore.removePendingItems(importedIds)
      }

      runOnUiThread {
        renderSharedImports()
        when {
          failures.isEmpty() -> updateStatus(getString(R.string.shared_import_queued, importedIds.size))
          importedIds.isNotEmpty() -> updateStatus(
            getString(
              R.string.shared_import_partial_failed,
              importedIds.size,
              failures.size,
            )
          )
          else -> showPairingError(failures.joinToString(separator = "\n"))
        }
      }
    }
  }

  private fun reloadSharedImports() {
    pendingSharedImports = sharedImportStore.loadPendingItems()
    renderSharedImports()
  }

  private fun exportLatestReceivedFile(uri: Uri) {
    exportReceivedFileButton.isEnabled = false
    updateStatus(getString(R.string.export_file_writing))
    backgroundExecutor.execute {
      try {
        val outputStream = contentResolver.openOutputStream(uri)
          ?: throw IOException(getString(R.string.export_file_failed))
        val fileName = roomController.writeLatestReceivedFile(outputStream)
        runOnUiThread {
          updateStatus(getString(R.string.export_file_success, fileName))
          exportReceivedFileButton.isEnabled = roomController.hasLatestReceivedFile()
        }
      } catch (error: Exception) {
        runOnUiThread {
          exportReceivedFileButton.isEnabled = roomController.hasLatestReceivedFile()
          showPairingError(error.message ?: getString(R.string.export_file_failed))
        }
      }
    }
  }

  private fun readPickedFile(uri: Uri): PickedFilePayload {
    runCatching {
      contentResolver.takePersistableUriPermission(
        uri,
        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )
    }
    val mimeType = contentResolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
    val name = queryDisplayName(uri).ifBlank {
      uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "shared-file"
    }
    val buffer = contentResolver.openInputStream(uri)?.use { input ->
      input.readBytes()
    } ?: throw IOException(getString(R.string.pick_file_failed))

    return PickedFilePayload(
      name = name,
      mimeType = mimeType,
      relativePath = name,
      buffer = buffer,
      sourceUri = uri.toString(),
    )
  }

  private fun readSharedImportPayload(uri: Uri): SharedImportPayload {
    runCatching {
      contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )
    }
    val mimeType = contentResolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
    val name = queryDisplayName(uri).ifBlank {
      uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "shared-file"
    }
    val buffer = contentResolver.openInputStream(uri)?.use { input ->
      input.readBytes()
    } ?: throw IOException(getString(R.string.shared_import_failed))

    return SharedImportPayload(
      name = name,
      relativePath = name,
      mimeType = mimeType,
      buffer = buffer,
    )
  }

  private fun queryDisplayName(uri: Uri): String {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (!cursor.moveToFirst()) {
        return ""
      }
      val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
      if (index < 0) {
        return ""
      }
      return cursor.getString(index).orEmpty()
    }

    return ""
  }
}
