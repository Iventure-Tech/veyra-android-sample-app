package co.veyra.bank.wallet

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.AnimationSet
import android.view.animation.ScaleAnimation
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import co.veyra.bank.CardRequestIds
import co.veyra.bank.QrRowStates
import co.veyra.bank.R
import co.veyra.bank.databinding.ActivityPayBinding
import co.veyra.bank.outcomeText
import co.veyra.common.outcome.ResponseStatus
import co.veyra.wallet.sdk.ActivationMethodInfo
import co.veyra.wallet.sdk.ActivationMethods
import co.veyra.wallet.sdk.WalletTapEvent
import co.veyra.common.VeyraEnvironment
import co.veyra.wallet.sdk.VeyraWalletSdk
import co.veyra.wallet.sdk.TransactionSummary
import co.veyra.wallet.sdk.VeyraWalletSdkConfig
import co.veyra.wallet.sdk.Token
import co.veyra.wallet.sdk.TokenStatusUpdateResponse
import co.veyra.wallet.sdk.TransactionResponse
import co.veyra.wallet.sdk.util.CurrencyUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class PayActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPayBinding
    private lateinit var sdk: VeyraWalletSdk
    private lateinit var cardAdapter: CardAdapter
    private var currentPage = 0
    private val pendingObserverRefs = mutableSetOf<String>()
    // The SDK fires the CPM QR's expiry via showQrToPay(onExpired=…), but the QR dialog
    // UI is built only after the QR is created — this trampoline lets the dialog install the actual
    // "blank the code" action once its views exist.
    private var onQrExpired: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // VeyraSdk facade owns the exclusive NFC mode (fully SDK-managed) and has already
        // initialised the wallet SDK; re-initialising here is an idempotent no-op that
        // keeps this flow openable standalone.
        co.veyra.bank.VeyraBank.ensureInitialized(this)
        sdk = VeyraWalletSdk.initialize(this, co.veyra.bank.VeyraBank.customerId(this), co.veyra.bank.VeyraBank.walletConfig(this), co.veyra.bank.VeyraBank.provider(), activity = this)

        binding = ActivityPayBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupViewPager()
        setupSettingsButton()
        setupFab()
        loadCards()
        observeCardState()
    }

    /**
     * The SDK tells us when a token's stored truth changes, instead of us finding out on the next
     * read.
     *
     * Registered here, once, rather than per token page: the issuer can suspend a token while this
     * screen is *already up*, which is the case the observers exist for — without them the token
     * stays drawn as usable until something makes the list reload, and the customer taps a dead
     * token.
     *
     * `loadCards()` in [onResume] deliberately stays: these are notifications, not the source of
     * truth, and they do not replay — an app that was backgrounded when the status changed learns
     * it from the store on the way back in.
     */
    private fun observeCardState() {
        sdk.observeTokenStatusChanged { change ->
            // Already on the main thread (the SDK hops for us), so touching views is safe here.
            Log.d(TAG, "token ${change.tokenUniqueReference} -> ${change.rawStatus} (canPay=${change.canPay})")
            loadCards()
            if (!change.canPay) {
                Toast.makeText(
                    this,
                    "A token was ${change.rawStatus.lowercase()} by your bank",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        // The keys ran out (or came back) — redraw so the token's requires-online state is current.
        sdk.observeTokenKeyStateChanged { state ->
            Log.d(TAG, "token ${state.tokenUniqueReference} requiresOnline=${state.requiresOnline}")
            loadCards()
        }
        // Tap-to-pay at a terminal, for whichever token is active. Main thread.
        sdk.observeTapEvents { event ->
            when (event) {
                is WalletTapEvent.TransactionStarted ->
                    Log.i(TAG, "Transaction started for token: ${event.tokenUniqueReference}")
                is WalletTapEvent.TransactionCompleted -> handleTransactionResponse(event.response)
            }
        }
    }

    // ── ViewPager ──────────────────────────────────────────────────────────────

    private fun setupViewPager() {
        cardAdapter = CardAdapter().apply {
            onAddCardClick = { navigateToTokenizationRequest() }
            onTokenClick = { token, _ -> handleTokenClick(token) }
        }

        binding.cardsViewPager.adapter = cardAdapter
        binding.cardsViewPager.offscreenPageLimit = 1
        binding.cardsViewPager.isUserInputEnabled = true

        // Disable over-scroll glow and nested scrolling on the internal RecyclerView
        binding.cardsViewPager.post {
            (binding.cardsViewPager.getChildAt(0) as? RecyclerView)?.apply {
                overScrollMode = RecyclerView.OVER_SCROLL_NEVER
                isNestedScrollingEnabled = false
            }
        }

        // Clean peek transformer: slight scale + alpha for side tokens, gap between pages
        val gapPx = (12 * resources.displayMetrics.density).toInt()
        binding.cardsViewPager.setPageTransformer { page, position ->
            val absPos = abs(position)
            page.translationX = position * -gapPx.toFloat()
            page.scaleX = 1f - 0.06f * absPos
            page.scaleY = 1f - 0.06f * absPos
            page.alpha = 1f - 0.3f * absPos
        }

        binding.cardsViewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                currentPage = position
                updateActivitySectionForCurrentCard()
                activateNFCForPosition(position)
            }
        })

    }

    // ── Settings cog ──────────────────────────────────────────────────────────

    private fun setupSettingsButton() {
        binding.settingsButton.setOnClickListener { view ->
            val popup = PopupMenu(this, view)
            val currentItem = cardAdapter.getCardItem(currentPage)
            val tokenRef = (currentItem as? CardItem.Token)?.token?.tokenUniqueReference

            popup.menu.add(0, MENU_REMOVE_TOKEN, 0, "Remove token").apply {
                isEnabled = tokenRef != null
            }

            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_REMOVE_TOKEN -> {
                        if (tokenRef != null) confirmRemoveToken(tokenRef)
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }
    }

    private fun confirmRemoveToken(tokenUniqueReference: String) {
        AlertDialog.Builder(this)
            .setTitle("Remove token")
            .setMessage("Are you sure you want to remove this token from your wallet?")
            .setPositiveButton("Remove") { _, _ -> removeToken(tokenUniqueReference) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun removeToken(tokenUniqueReference: String) {
        // Remove names the add-token attempt that created the token; on APPROVED the SDK removes the
        // token from this phone. A token with no recorded id is removed by its token reference.
        val clientRequestId = CardRequestIds.get(this, tokenUniqueReference)
        val onAnswer: (TokenStatusUpdateResponse) -> Unit = { response ->
            when (response.responseStatus) {
                ResponseStatus.APPROVED -> {
                    CardRequestIds.forget(this, tokenUniqueReference)
                    Toast.makeText(this, "Token removed", Toast.LENGTH_SHORT).show()
                    loadCards()
                }
                // The removal may have gone through — don't send it again.
                ResponseStatus.PENDING ->
                    Toast.makeText(this, getString(R.string.outcome_processing), Toast.LENGTH_LONG).show()
                // NOT_SENT or FAILED: the token is still there; say why.
                else -> Toast.makeText(
                    this,
                    "Failed to remove token: " + outcomeText(response.responseStatusReason, response.message, getString(R.string.error_occurred)),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        if (clientRequestId != null) sdk.deactivateDigitise(clientRequestId, onAnswer)
        else sdk.deactivateToken(tokenUniqueReference, onAnswer)
    }

    // ── FAB ───────────────────────────────────────────────────────────────────

    private fun setupFab() {
        binding.addCardFab.setOnClickListener { navigateToTokenizationRequest() }
        // Scan-to-pay (MPM QR rail): pay a merchant by scanning their displayed QR.
        binding.scanToPayFab.setOnClickListener {
            startActivity(android.content.Intent(this, ScanToPayActivity::class.java))
        }
        // Show-QR-to-pay (CPM rail): the merchant scans the customer's QR. Amount
        // first (dynamic CPM — it is bound inside the QR's cryptogram); the SDK asks for the
        // CDCVM itself as part of rendering.
        binding.showQrFab.setOnClickListener { promptAmountForPaymentQr() }
    }

    // ── Show QR to pay (CPM) ──────────────────────────────────────────────────

    private fun promptAmountForPaymentQr() {
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "0.00"
        }
        AlertDialog.Builder(this)
            .setTitle("Show QR to pay")
            .setMessage("Enter the amount the merchant stated (₦):")
            .setView(input)
            .setPositiveButton("Continue") { _, _ ->
                val naira = input.text.toString().toDoubleOrNull()
                if (naira == null || naira <= 0.0) {
                    Toast.makeText(this, "Enter a valid amount", Toast.LENGTH_SHORT).show()
                } else {
                    showPaymentQr((naira * 100).toLong())
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPaymentQr(amountMinorUnits: Long) {
        val amountText = "₦%,.2f".format(amountMinorUnits / 100.0)
        // No authentication call — showQrToPay raises the OS sheet itself, once per render (a
        // regenerate after expiry asks again). The SDK owns the expiry timer and fires onExpired
        // when the QR lapses.
        sdk.showQrToPay(
            amountMinorUnits,
            onExpired = { onQrExpired?.invoke() },
        ) { result ->
            // The Result fails only on a setup mistake (VeyraError) — a bug in this app's
            // integration, found in development. Every refusal is an outcome on the QR itself.
            val qr = result.getOrElse { setupError ->
                Log.e(TAG, "showQrToPay: setup error", setupError)
                Toast.makeText(this, setupError.message, Toast.LENGTH_LONG).show()
                return@showQrToPay
            }
            when {
                qr.responseStatus == ResponseStatus.APPROVED -> showPaymentQrDialog(qr, amountText)
                // NOT_SENT: no QR was made (AUTH_CANCELLED, ONLINE_REQUIRED…). A device-not-bound
                // refusal has already been shown by the onDeviceNotBound callback registered when
                // this token was armed; don't say it twice.
                qr.responseStatusReason == "DEVICE_NOT_BOUND" -> Unit
                else -> Toast.makeText(
                    this,
                    outcomeText(qr.responseStatusReason, qr.message, getString(R.string.error_occurred)),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun showPaymentQrDialog(qr: co.veyra.wallet.sdk.PaymentQr, amountText: String) {
        // An APPROVED render always carries these three.
        val payload = checkNotNull(qr.payload)
        val tokenUniqueReference = checkNotNull(qr.tokenUniqueReference)
        val transactionHash = checkNotNull(qr.transactionHash)
        val density = resources.displayMetrics.density
        val qrBitmap = encodeQrBitmap(payload)
        val qrImage = android.widget.ImageView(this).apply {
            setPadding((24 * density).toInt(), (24 * density).toInt(), (24 * density).toInt(), (8 * density).toInt())
            setImageBitmap(qrBitmap)
        }
        // When the QR lapses or the payment settles, the code must become UNSCANNABLE —
        // a dimmed QR is still machine-readable, so another device could scan a no-longer-valid
        // code. Swap in a solid placeholder of the same size so nothing decodable remains.
        val blankQr = { qrImage.setImageBitmap(blankQrPlaceholder(qrBitmap.width, qrBitmap.height)) }
        val countdown = android.widget.TextView(this).apply {
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, (16 * density).toInt())
        }
        // The settle outcome, shown inline once the gateway reconcile catches it
        // ("Paid — <merchant>" / "Declined").
        val outcome = android.widget.TextView(this).apply {
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, (16 * density).toInt())
            visibility = android.view.View.GONE
        }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(qrImage)
            addView(countdown)
            addView(outcome)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Show to merchant — $amountText")
            .setView(container)
            .setNegativeButton("Done", null)
            .setNeutralButton("New QR") { _, _ -> showPaymentQr(qr.amountMinorUnits) }
            .create()
        dialog.show()
        // The SDK owns the expiry timer (showQrToPay(onExpired=…)); it fires the blank
        // via this trampoline when the QR lapses — a lapsed QR must not stay scannable.
        onQrExpired = {
            blankQr()
            countdown.text = "Expired — tap New QR"
        }
        // Cosmetic per-second countdown only (the blanking trigger is the SDK callback above; the
        // provider also enforces a freshness window server-side).
        val timer = object : android.os.CountDownTimer(qr.expiresAtEpochMillis - System.currentTimeMillis(), 1000) {
            override fun onTick(millisUntilFinished: Long) {
                countdown.text = "Expires in ${millisUntilFinished / 1000}s"
            }
            override fun onFinish() { /* SDK onExpired handles the blank + label */ }
        }.also { it.start() }
        // Watch this payment's stored row while the dialog is up, so the outcome lands on screen as
        // soon as the SDK has it. The SDK checks the payment with the gateway by itself, as often as
        // the gateway asks it to; this reads the phone's own store and sends nothing. Stops on a
        // final status or when the dialog is dismissed.
        // The code is used once the merchant has charged it, so it comes down while the wait goes on.
        val takeQrDown = { message: String ->
            onQrExpired = null
            sdk.cancelQrExpiry()
            countdown.visibility = android.view.View.GONE
            outcome.visibility = android.view.View.VISIBLE
            outcome.text = message
            outcome.setTextColor(android.graphics.Color.parseColor("#E65100"))
            blankQr()
        }
        val settlePoll = watchCpmPayment(
            tokenUniqueReference,
            transactionHash,
            // The merchant charged this QR and the payment has no outcome yet.
            onCharged = { takeQrDown(getString(R.string.payment_charged_pending_wallet_message)) },
            // The bank accepted it: debited, credit queued. Not final.
            onAccepted = { takeQrDown(getString(R.string.payment_accepted_wallet_message)) },
        ) { approved, merchant ->
            // Settled — stop the expiry watch so it can't later overwrite the outcome with "Expired".
            onQrExpired = null
            sdk.cancelQrExpiry()
            countdown.visibility = android.view.View.GONE
            outcome.visibility = android.view.View.VISIBLE
            outcome.text = if (approved) "Paid" + (merchant?.let { " — $it" } ?: "") else "Declined"
            outcome.setTextColor(if (approved) android.graphics.Color.parseColor("#2E7D32") else android.graphics.Color.parseColor("#C62828"))
            blankQr()
        }
        dialog.setOnDismissListener {
            timer.cancel()
            settlePoll.cancel()
            // Stop the SDK expiry watch so its callback can't fire into a dismissed dialog.
            onQrExpired = null
            sdk.cancelQrExpiry()
        }
    }

    /**
     * Watch the stored row of the payment behind a displayed CPM QR and report what happens to it:
     * charged (the merchant scanned and charged the code; no outcome yet), accepted (debited, credit
     * queued) and the final outcome. It reads the SDK's own store on a short local timer and makes
     * no network call: the SDK keeps the row up to date, checking with the gateway as often as the
     * gateway asks. The hash is unique per render, so only the row for this QR can move the
     * display. "QR payment" is the placeholder until the gateway names the merchant, so don't
     * show it as a merchant name.
     */
    private fun watchCpmPayment(
        tokenUniqueReference: String,
        transactionHash: String,
        onCharged: () -> Unit,
        onAccepted: () -> Unit,
        onSettled: (approved: Boolean, merchantName: String?) -> Unit,
    ): kotlinx.coroutines.Job = lifecycleScope.launch {
        var charged = false
        var accepted = false
        while (isActive) {
            kotlinx.coroutines.delay(CPM_ROW_WATCH_INTERVAL_MS)
            // A local read. The newest rows are enough: this payment was recorded moments ago.
            val row = withContext(Dispatchers.IO) { sdk.getTransactions(tokenUniqueReference, 20) }
                .firstOrNull { it.transactionHash.equals(transactionHash, ignoreCase = true) }
                ?: continue
            when (QrRowStates.shownQr(row.authorizationStatus, row.isCharged)) {
                // Not charged yet: the QR stays up to be scanned.
                QrRowStates.ShownQr.WAITING -> Unit
                // Only a final status settles the display.
                QrRowStates.ShownQr.FINAL -> {
                    val name = row.merchantName.takeIf { it != "QR payment" }
                    onSettled(row.authorizationStatus.equals("APPROVED", ignoreCase = true), name)
                    return@launch
                }
                // ACCEPTED is not final: say so once, and keep watching for the final status.
                QrRowStates.ShownQr.ACCEPTED -> if (!accepted) {
                    accepted = true
                    onAccepted()
                }
                // The merchant's charge has reached the gateway and has no outcome yet: the code
                // is used. Say so once, and keep watching.
                QrRowStates.ShownQr.CHARGED_PENDING -> if (!charged) {
                    charged = true
                    onCharged()
                }
            }
        }
    }

    private fun encodeQrBitmap(payload: String): android.graphics.Bitmap {
        val size = 512
        val matrix = com.google.zxing.qrcode.QRCodeWriter()
            .encode(payload, com.google.zxing.BarcodeFormat.QR_CODE, size, size)
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bitmap.setPixel(x, y, if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        }
        return bitmap
    }

    /**
     * A same-size solid placeholder that replaces the QR once it lapses/settles, so no
     * scannable modules remain on screen (a dimmed QR is still machine-readable).
     */
    private fun blankQrPlaceholder(width: Int, height: Int): android.graphics.Bitmap =
        android.graphics.Bitmap.createBitmap(
            width.coerceAtLeast(1), height.coerceAtLeast(1), android.graphics.Bitmap.Config.RGB_565,
        ).apply { eraseColor(android.graphics.Color.parseColor("#EEEEEE")) }

    // ── Tokens loading ─────────────────────────────────────────────────────────

    private fun loadCards() {
        if (!::cardAdapter.isInitialized) return
        lifecycleScope.launch {
            try {
                // getTokens() does synchronous DataStore + Android-Keystore reads (per-token
                // provisioning-bundle checks); keep it off the UI thread so a load that overlaps a
                // background storage write can't stall the main thread into an ANR.
                val tokens = withContext(Dispatchers.IO) { sdk.getTokens() }
                startObserversForPendingTokens(tokens)
                if (tokens.isEmpty()) {
                    cardAdapter.submitList(emptyList())
                    binding.cardsViewPager.visibility = View.GONE
                    binding.noCardsText.visibility = View.VISIBLE
                    binding.activitySection.visibility = View.GONE
                } else {
                    Log.d(TAG, "loadCards: ${tokens.size} token(s): " +
                        tokens.joinToString { it.tokenUniqueReference.takeLast(4) })
                    val cardItems = tokens.map { token ->
                        CardItem.Token(token, token.requiresActivation && !token.activationMethods.isNullOrEmpty())
                    }
                    // No pay affordance while the active token must go online first —
                    // both rails (scan-to-pay and show-QR) are disabled; the token renders frozen.
                    // The same goes for a token whose payment data is missing: it cannot pay.
                    val activeRequiresOnline = tokens.firstOrNull { it.isSelected }
                        ?.let { it.requiresOnline || it.cardDataMissing } == true
                    binding.scanToPayFab.isEnabled = !activeRequiresOnline
                    binding.scanToPayFab.alpha = if (activeRequiresOnline) 0.4f else 1f
                    binding.showQrFab.isEnabled = !activeRequiresOnline
                    binding.showQrFab.alpha = if (activeRequiresOnline) 0.4f else 1f
                    binding.cardsViewPager.visibility = View.VISIBLE
                    binding.noCardsText.visibility = View.GONE
                    cardAdapter.submitList(cardItems) {
                        // Defer past the ViewPager's first layout: on initial load this commit
                        // callback fires before page 0 is laid out, so the activity section wasn't
                        // populating until a later page-change (e.g. returning from "view more")
                        // re-triggered it. post() runs it once the current token is settled.
                        binding.cardsViewPager.post { updateActivitySectionForCurrentCard() }
                        // Activate NFC for whichever token is currently in focus.
                        // Doing this in the commit callback guarantees the adapter has the
                        // fresh token objects before we read currentPage, avoiding a race
                        // where activateNFCForPosition reads a stale (or wrong) token.
                        activateNFCForPosition(currentPage)
                    }
                }
                binding.addCardFab.visibility = View.VISIBLE
            } catch (e: Exception) {
                Log.e(TAG, "Error loading tokens", e)
                cardAdapter.submitList(emptyList())
                binding.cardsViewPager.visibility = View.GONE
                binding.noCardsText.visibility = View.VISIBLE
                binding.addCardFab.visibility = View.VISIBLE
            }
        }
    }

    // ── Activity section (recent transactions) ────────────────────────────────

    private val activityDateFormat = SimpleDateFormat("MMM d", Locale.getDefault())

    private fun updateActivitySectionForCurrentCard() {
        val item = cardAdapter.getCardItem(currentPage)
        if (item !is CardItem.Token) {
            Log.d(TAG, "activity: page $currentPage is not a token → section hidden")
            binding.activitySection.visibility = View.GONE
            return
        }
        val token = item.token
        binding.activitySection.visibility = View.VISIBLE

        val transactions = sdk.getTransactions(token.tokenUniqueReference, 3)
        Log.d(TAG, "activity: token ${token.tokenUniqueReference.takeLast(4)} at page $currentPage → " +
            "showing ${transactions.size} recent tx")
        binding.activityTransactionsList.removeAllViews()
        if (transactions.isEmpty()) {
            binding.activityNoTransactionsText.visibility = View.VISIBLE
            binding.activityTransactionsList.visibility = View.GONE
        } else {
            binding.activityNoTransactionsText.visibility = View.GONE
            binding.activityTransactionsList.visibility = View.VISIBLE
            for (tx in transactions) {
                val row = layoutInflater.inflate(R.layout.item_transaction, binding.activityTransactionsList, false)
                row.findViewById<TextView>(R.id.transactionMerchant).text = extractMerchantName(tx.merchantName)
                val txDateMs = try {
                    tx.localTransactionDateTime?.let {
                        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.getDefault()).parse(it)?.time
                    }
                } catch (e: Exception) { null }
                row.findViewById<TextView>(R.id.transactionDate).text =
                    if (txDateMs != null) activityDateFormat.format(Date(txDateMs)) else ""
                row.findViewById<TextView>(R.id.transactionAmount).text =
                    CurrencyUtils.formatAmount(tx.amountMinorUnits, tx.currencyCode)
                row.setOnClickListener {
                    startActivity(TransactionDetailActivity.intent(this, tx))
                }
                binding.activityTransactionsList.addView(row)
            }
        }

        val ref = token.tokenUniqueReference
        if (!ref.isNullOrBlank()) {
            binding.viewMoreActivityButton.visibility = View.VISIBLE
            binding.viewMoreActivityButton.setOnClickListener {
                startActivity(TransactionHistoryActivity.intent(this, ref))
            }
        } else {
            binding.viewMoreActivityButton.visibility = View.GONE
        }
    }

    // ── Token click: activation flow only ────────────────────────────────────

    private fun handleTokenClick(token: Token) {
        val methods = token.activationMethods.orEmpty()
        if (token.requiresActivation && methods.isNotEmpty()) {
            val ref = token.tokenUniqueReference
            if (methods.size == 1) {
                startSingleMethodActivation(token.tokenUniqueReference.orEmpty(), methods.single(), ref)
            } else {
                startActivity(ActivationMethodSelectionActivity.intent(this, token.tokenUniqueReference.orEmpty(), methods, ref))
            }
        }
        // No expand — NFC is activated automatically when the token is swiped into focus
    }

    private fun startSingleMethodActivation(tokenId: String, method: ActivationMethodInfo, tokenUniqueReference: String? = null) {
        when (method.medium) {
            ActivationMethods.MASKED_EMAIL,
            ActivationMethods.MASKED_MOBILE_PHONE ->
                startActivity(ActivationOtpActivity.intent(this, tokenId, method.medium, tokenUniqueReference, activationMethodContact = method.contact.orEmpty()))
            ActivationMethods.CALL_CENTER_PHONE ->
                startActivity(ActivationInfoActivity.intentCallCenter(this, tokenId, method.contact.orEmpty()))
            ActivationMethods.AUTOMATED_CALL_CENTER_PHONE ->
                startActivity(ActivationInfoActivity.intentAutomatedCallCenter(this, tokenId, method.contact.orEmpty()))
            ActivationMethods.WEBSITE ->
                startActivity(ActivationInfoActivity.intentWebsite(this, tokenId, method.contact.orEmpty()))
            ActivationMethods.MOBILE_APPLICATION ->
                startActivity(ActivationInfoActivity.intentIssuerApp(this, tokenId, method.contact.orEmpty()))
            else ->
                startActivity(ActivationMethodSelectionActivity.intent(this, tokenId, listOf(method), tokenUniqueReference))
        }
    }

    // ── NFC activation ────────────────────────────────────────────────────────

    private fun activateNFCForPosition(position: Int) {
        val item = cardAdapter.getCardItem(position) as? CardItem.Token ?: return
        activateNFCForToken(item.token)
    }

    /** The token whose refusals this screen is observing — the active one. */
    private var observedRefusalRef: String? = null

    private fun activateNFCForToken(token: Token) {
        val ref = token.tokenUniqueReference ?: return
        try {
            observeRefusals(ref)
            val selection = sdk.setActiveToken(ref)
            // The selection answers synchronously: CARD_DATA_MISSING (remove the token and add it
            // again) or CARD_NOT_FOUND.
            if (!selection.selected) {
                Toast.makeText(this, selection.message ?: "This token can't be selected", Toast.LENGTH_LONG).show()
                loadCards()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error activating NFC for token", e)
        }
    }

    /**
     * Payments the active token could not carry, refused before anything was sent. Without these the
     * terminal shows a decline and the wallet says nothing, so the payer has no idea whether
     * waiting, retrying or using another token would help. Callbacks arrive on the main thread.
     */
    private fun observeRefusals(ref: String) {
        if (observedRefusalRef == ref) return
        observedRefusalRef?.let { sdk.stopObservingPaymentRefusals(it) }
        observedRefusalRef = ref
        sdk.observePaymentRefusals(
            tokenUniqueReference = ref,
            onRequireOnline = { event ->
                Toast.makeText(
                    this,
                    "Connect to the internet to pay ${formatMinor(event.amountMinorUnits)}",
                    Toast.LENGTH_LONG,
                ).show()
            },
            onAmountExceedCardLimit = { event ->
                // Deliberately NOT "go online": a refreshed key carries the same cap, so that
                // advice would send the payer round a loop that cannot succeed.
                val limit = event.cardLimitMinorUnits
                Toast.makeText(
                    this,
                    if (limit != null) {
                        "${formatMinor(event.amountMinorUnits)} is over this token's " +
                            "${formatMinor(limit)} payment limit — try a smaller amount or another token"
                    } else {
                        "This amount is too large for this token — try a smaller amount or another token"
                    },
                    Toast.LENGTH_LONG,
                ).show()
            },
            // The token was added on another device, or before this app was reinstalled, and will
            // never be given payment keys here. Neither going online nor a smaller amount helps —
            // only removing the token and adding it again on this phone. Fires for the tap and for
            // both QR rails while this token is the active one.
            onDeviceNotBound = {
                Toast.makeText(this, R.string.device_not_bound_refusal, Toast.LENGTH_LONG).show()
                loadCards()
            },
        )
    }

    /** Minor units → display amount, for the refusal messages above. */
    private fun formatMinor(amountMinorUnits: Long): String =
        co.veyra.wallet.sdk.util.CurrencyUtils.formatAmount(amountMinorUnits)

    // ── Transaction response ──────────────────────────────────────────────────

    private fun handleTransactionResponse(response: TransactionResponse) {
        when (response.status) {
            "APPROVED" -> {
                showTransactionSuccessCheckmark()
                Toast.makeText(this, "Transaction approved", Toast.LENGTH_SHORT).show()
            }
            "DECLINED" -> Toast.makeText(this, "Transaction declined: ${response.message}", Toast.LENGTH_LONG).show()
            "ERROR" -> Toast.makeText(this, "Transaction error: ${response.message}", Toast.LENGTH_LONG).show()
            else -> Toast.makeText(this, "Transaction completed: ${response.message}", Toast.LENGTH_SHORT).show()
        }
        loadCards()
    }

    private fun showTransactionSuccessCheckmark() {
        val checkmark = binding.transactionSuccessCheckmark
        checkmark.visibility = View.VISIBLE
        checkmark.alpha = 0f
        checkmark.scaleX = 0.5f
        checkmark.scaleY = 0.5f

        val animSet = AnimationSet(true).apply {
            addAnimation(AlphaAnimation(0f, 1f).apply { duration = 300; fillAfter = true })
            addAnimation(ScaleAnimation(0.5f, 1f, 0.5f, 1f,
                Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f).apply { duration = 300; fillAfter = true })
        }
        checkmark.startAnimation(animSet)
        checkmark.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(300)
            .withEndAction {
                checkmark.postDelayed({
                    checkmark.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(400)
                        .withEndAction { checkmark.visibility = View.GONE }.start()
                }, 1000)
            }.start()
    }

    // ── Activation observer management ───────────────────────────────────────

    private fun startObserversForPendingTokens(tokens: List<Token>) {
        val allRefs = tokens.mapNotNull { it.tokenUniqueReference }.toSet()
        val activeRefs = tokens.filter { !it.requiresActivation }.mapNotNull { it.tokenUniqueReference }.toSet()
        pendingObserverRefs.filter { it in activeRefs || it !in allRefs }.forEach { ref ->
            sdk.stopActivationObserver(ref)
            pendingObserverRefs.remove(ref)
        }
        tokens.filter { it.requiresActivation && !it.activationMethods.isNullOrEmpty() }
            .mapNotNull { it.tokenUniqueReference }
            .filter { it !in pendingObserverRefs || !sdk.hasActivationObserver(it) }
            .forEach { ref ->
                pendingObserverRefs.add(ref)
                sdk.observeActivation(
                    tokenUniqueReference = ref,
                    onActivated = {
                        pendingObserverRefs.remove(ref)
                        loadCards()
                    },
                    onTimeout = { pendingObserverRefs.remove(ref) }
                )
            }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onResume() {
        super.onResume()
        pendingObserverRefs.forEach { sdk.resumeActivationObserver(it) }
        if (::cardAdapter.isInitialized) loadCards()
        // NFC activation is handled by loadCards() commit callback and onPageSelected.
        // Do NOT call activateNFCIfCardAvailable() here — it always activates tokens.first()
        // regardless of currentPage, which swaps the active token mid-transaction if the
        // NFC field is still live when onResume fires (e.g. returning from detail screen).
    }

    override fun onPause() {
        super.onPause()
        pendingObserverRefs.forEach { sdk.pauseActivationObserver(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        pendingObserverRefs.forEach { sdk.stopActivationObserver(it) }
        pendingObserverRefs.clear()
        // These hold a reference to this Activity, so clear them with it. Registration is
        // single-listener ("last registration wins"), so a recreated Activity replaces rather than
        // stacks — but a destroyed one must not be called back into.
        sdk.stopObservingTokenStatusChanged()
        sdk.stopObservingTokenKeyStateChanged()
        sdk.stopObservingTapEvents()
        observedRefusalRef?.let { sdk.stopObservingPaymentRefusals(it) }
        observedRefusalRef = null
    }

    private fun navigateToTokenizationRequest() {
        startActivity(Intent(this, TokenizationRequestActivity::class.java))
    }

    companion object {
        private const val TAG = "PayActivity"
        private const val MENU_REMOVE_TOKEN = 1
        // How often the shown-QR dialog re-reads its payment's stored row. A read of the phone's
        // own store: nothing is sent. How often the gateway is asked is the SDK's business.
        private const val CPM_ROW_WATCH_INTERVAL_MS = 1000L
    }
}
