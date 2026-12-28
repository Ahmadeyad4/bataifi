package com.bataifi

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.net.Uri
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

class MainActivity : Activity() {

    private lateinit var store: CardStore
    private var cards: MutableList<CardItem> = mutableListOf()
    private var nfcAdapter: NfcAdapter? = null

    private var unlocked = false
    private var screen = "lock"
    private var currentCard: CardItem? = null
    private var expectingUnlock = false
    private var warnedNoLock = false

    // Edit-screen field references, so an NFC tap can fill them.
    private var editingId: Long? = null
    private var fName: EditText? = null
    private var fType: Spinner? = null
    private var fNumber: EditText? = null
    private var fHolder: EditText? = null
    private var fExpiry: EditText? = null
    private var fPin: EditText? = null
    private var fCvv: EditText? = null
    private var fIssuer: EditText? = null
    private var fNotes: EditText? = null
    private var fUid: EditText? = null
    private var nfcStatus: TextView? = null

    // In-app update state. The partial download lives in filesDir so
    // pause/resume survives closing the app.
    private var updateStatusView: TextView? = null
    private var updateProgressView: ProgressBar? = null
    private var checkUpdateBtn: Button? = null
    private var downloadUpdateBtn: Button? = null
    private var pauseUpdateBtn: Button? = null
    private var installUpdateBtn: Button? = null
    private var latestTag: String? = null
    private var latestNumber = 0L
    private var latestApkUrl: String? = null
    private var latestApkSize = -1L
    @Volatile private var downloading = false
    @Volatile private var pauseRequested = false
    @Volatile private var downloadConn: HttpURLConnection? = null
    private var checkingUpdate = false
    private var pendingInstall = false
    private var expectingExternal = false

    private val hideHandler = Handler(Looper.getMainLooper())
    private var hideRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        store = CardStore(this)
        cards = store.load()
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        showLock()
        requestUnlock()
    }

    override fun onResume() {
        super.onResume()
        if (expectingExternal) {
            // Back from the system installer or the install-permission
            // settings: stay unlocked, and continue a pending install.
            expectingExternal = false
            if (pendingInstall && canInstallPackages()) {
                pendingInstall = false
                openInstaller()
            } else if (pendingInstall) {
                setUpdateStatus(
                    "بعد ما انسمح لبطايفي بتثبيت التطبيقات. اضغط «تثبيت التحديث» واسمح له من الشاشة اللي تفتح."
                )
            }
            refreshUpdateButtons()
            return
        }
        if (!unlocked && !expectingUnlock) {
            showLock()
            requestUnlock()
        } else if (unlocked && fName != null) {
            enableReaderMode()
        }
    }

    override fun onStop() {
        super.onStop()
        disableReaderMode()
        if (!expectingUnlock && !expectingExternal) {
            // Coming back from the background asks for the device lock again.
            unlocked = false
            cancelPendingHide()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            !unlocked -> super.onBackPressed()
            screen == "detail" -> showList()
            screen == "edit" -> {
                val card = currentCard
                if (card == null) showList() else showDetail(card)
            }
            else -> super.onBackPressed()
        }
    }

    // ---------- lock ----------

    private fun requestUnlock() {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!keyguard.isDeviceSecure) {
            unlocked = true
            showList()
            if (!warnedNoLock) {
                warnedNoLock = true
                AlertDialog.Builder(this)
                    .setTitle("تنبيه")
                    .setMessage(
                        "هاتفك ما بيه قفل شاشة (بصمة أو رمز)، فأي شخص يمسك " +
                            "الهاتف يقدر يفتح بطايفي ويشوف رموز بطاقاتك. " +
                            "فعّل قفل الشاشة من إعدادات الهاتف لحمايتها."
                    )
                    .setPositiveButton("فهمت", null)
                    .show()
            }
            return
        }
        @Suppress("DEPRECATION")
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            "بطايفي", "أكّد هويتك بالبصمة أو رمز قفل الهاتف"
        )
        if (intent == null) {
            unlocked = true
            showList()
            return
        }
        expectingUnlock = true
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_UNLOCK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_UNLOCK) {
            expectingUnlock = false
            if (resultCode == RESULT_OK) {
                unlocked = true
                showList()
            } else {
                unlocked = false
                showLock()
            }
        }
    }

    private fun showLock() {
        screen = "lock"
        clearEditRefs()
        val root = column()
        root.gravity = Gravity.CENTER
        root.addView(text("بطايفي", 34f, bold = true).apply {
            gravity = Gravity.CENTER
        })
        root.addView(text("بطاقاتك مقفلة", 17f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(24))
        })
        root.addView(button("فتح بالبصمة / رمز الهاتف") { requestUnlock() })
        setContentView(root)
    }

    // ---------- list ----------

    private fun showList() {
        screen = "list"
        currentCard = null
        clearEditRefs()
        disableReaderMode()
        cancelPendingHide()
        val root = column()
        root.addView(text("بطايفي", 28f, bold = true))
        root.addView(text("بطاقاتك محفوظة مشفرة على هذا الهاتف فقط", 14f).apply {
            setTextColor(Color.GRAY)
            setPadding(0, dp(2), 0, dp(14))
        })
        root.addView(button("＋ إضافة بطاقة") { showEdit(null) })

        if (cards.isEmpty()) {
            root.addView(text(
                "ما عندك بطاقات بعد.\nاضغط «إضافة بطاقة» وقرّب بطاقتك من الهاتف، " +
                    "أو املأ المعلومات يدوياً.",
                16f
            ).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(36), dp(8), 0)
            })
        } else {
            for (card in cards) root.addView(cardRow(card))
        }
        addUpdateSection(root)
        setContentView(scroll(root))
    }

    private fun cardRow(card: CardItem): View {
        val box = column()
        box.background = rounded(TEAL, dp(16))
        box.setPadding(dp(18), dp(14), dp(18), dp(14))
        box.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        box.addView(whiteText(card.name.ifBlank { "بطاقة بدون اسم" }, 19f, bold = true))
        box.addView(whiteText("${card.type}   •••• ${last4(card.number)}", 16f).apply {
            setPadding(0, dp(6), 0, 0)
        })
        if (card.expiry.isNotBlank()) {
            box.addView(whiteText("الانتهاء: ${card.expiry}", 14f).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        box.setOnClickListener { showDetail(card) }
        return box
    }

    // ---------- detail ----------

    private fun showDetail(card: CardItem) {
        screen = "detail"
        currentCard = card
        clearEditRefs()
        disableReaderMode()
        var revealed = false

        val root = column()
        root.addView(text(card.name.ifBlank { "بطاقة بدون اسم" }, 24f, bold = true))
        root.addView(text(card.type, 15f).apply { setTextColor(Color.GRAY) })

        val face = column()
        face.background = rounded(TEAL, dp(18))
        face.setPadding(dp(20), dp(18), dp(20), dp(18))
        face.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14); bottomMargin = dp(14) }

        val numberView = whiteText("", 21f, bold = true)
        val holderView = whiteText("", 16f)
        val expiryView = whiteText("", 16f)
        face.addView(numberView)
        face.addView(holderView.apply { setPadding(0, dp(10), 0, 0) })
        face.addView(expiryView.apply { setPadding(0, dp(4), 0, 0) })
        root.addView(face)

        val pinView = text("", 17f)
        val cvvView = text("", 17f)
        root.addView(pinView)
        root.addView(cvvView.apply { setPadding(0, dp(6), 0, dp(6)) })
        if (card.issuer.isNotBlank()) root.addView(text("الجهة / المصرف: ${card.issuer}", 16f))
        if (card.uid.isNotBlank()) root.addView(text("معرّف NFC: ${card.uid}", 14f).apply {
            setTextColor(Color.GRAY)
        })
        if (card.notes.isNotBlank()) root.addView(text("ملاحظات: ${card.notes}", 16f).apply {
            setPadding(0, dp(8), 0, 0)
        })

        fun render() {
            numberView.text = if (revealed) groupNumber(card.number)
            else "•••• •••• •••• ${last4(card.number)}"
            holderView.text = card.holder
            expiryView.text = if (card.expiry.isBlank()) "" else "الانتهاء: ${card.expiry}"
            pinView.text = "الرمز: " + when {
                card.pin.isBlank() -> "—"
                revealed -> card.pin
                else -> "••••"
            }
            cvvView.text = "CVV: " + when {
                card.cvv.isBlank() -> "—"
                revealed -> card.cvv
                else -> "•••"
            }
        }
        render()

        var revealButton: Button? = null
        revealButton = button("إظهار الرقم والرمز") {
            revealed = !revealed
            revealButton?.text = if (revealed) "إخفاء الرقم والرمز" else "إظهار الرقم والرمز"
            render()
            cancelPendingHide()
            if (revealed) {
                val r = Runnable {
                    revealed = false
                    revealButton?.text = "إظهار الرقم والرمز"
                    render()
                }
                hideRunnable = r
                hideHandler.postDelayed(r, REVEAL_MS)
            }
        }
        root.addView(revealButton)
        root.addView(button("تعديل") { showEdit(card) })
        root.addView(button("حذف البطاقة") {
            AlertDialog.Builder(this)
                .setTitle("حذف البطاقة")
                .setMessage("تحذف «${card.name.ifBlank { "هذه البطاقة" }}» نهائياً من الهاتف؟")
                .setPositiveButton("حذف") { _, _ ->
                    cards.removeAll { it.id == card.id }
                    store.save(cards)
                    showList()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        })
        root.addView(button("رجوع") { showList() })
        setContentView(scroll(root))
    }

    // ---------- add / edit ----------

    private fun showEdit(existing: CardItem?) {
        screen = "edit"
        currentCard = existing
        cancelPendingHide()
        editingId = existing?.id
        val root = column()
        root.addView(text(
            if (existing == null) "إضافة بطاقة" else "تعديل البطاقة",
            24f, bold = true
        ))

        val status = text("", 15f).apply {
            setTextColor(TEAL)
            setPadding(0, dp(8), 0, dp(4))
        }
        nfcStatus = status
        root.addView(button("قراءة بـNFC — قرّب البطاقة من الهاتف") {
            when {
                nfcAdapter == null ->
                    status.text = "هذا الهاتف ما بيه NFC. املأ المعلومات يدوياً."
                !nfcAdapter!!.isEnabled ->
                    status.text = "الـNFC مطفي. شغّله من إعدادات الهاتف ثم قرّب البطاقة."
                else -> {
                    enableReaderMode()
                    status.text = "جاهز… قرّب البطاقة من ظهر الهاتف وخليها ثابتة ثواني."
                }
            }
        })
        root.addView(status)

        fName = field(root, "اسم البطاقة (تختاره أنت)", existing?.name ?: "",
            InputType.TYPE_CLASS_TEXT)
        root.addView(text("نوع البطاقة", 15f, bold = true).apply {
            setPadding(0, dp(12), 0, dp(4))
        })
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CardItem.TYPES
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spinner.setSelection(
            CardItem.TYPES.indexOf(existing?.type ?: CardItem.TYPE_BANK).coerceAtLeast(0)
        )
        fType = spinner
        root.addView(spinner)

        fNumber = field(root, "رقم البطاقة", existing?.number ?: "",
            InputType.TYPE_CLASS_NUMBER)
        fHolder = field(root, "اسم صاحبها", existing?.holder ?: "",
            InputType.TYPE_CLASS_TEXT)
        fExpiry = field(root, "تاريخ الانتهاء (شهر/سنة، مثال 08/29)", existing?.expiry ?: "",
            InputType.TYPE_CLASS_TEXT)
        fPin = field(root, "الرمز PIN", existing?.pin ?: "",
            InputType.TYPE_CLASS_NUMBER)
        fCvv = field(root, "CVV (الأرقام خلف البطاقة)", existing?.cvv ?: "",
            InputType.TYPE_CLASS_NUMBER)
        fIssuer = field(root, "الجهة / المصرف", existing?.issuer ?: "",
            InputType.TYPE_CLASS_TEXT)
        fUid = field(root, "معرّف NFC (UID)", existing?.uid ?: "",
            InputType.TYPE_CLASS_TEXT)
        fNotes = field(root, "ملاحظات", existing?.notes ?: "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)

        root.addView(button("حفظ") { saveFromForm(existing) })
        root.addView(button("إلغاء") {
            if (existing == null) showList() else showDetail(existing)
        })

        setContentView(scroll(root))
        enableReaderMode()
    }

    private fun saveFromForm(existing: CardItem?) {
        val card = existing ?: CardItem()
        card.name = fName?.text?.toString()?.trim() ?: ""
        card.type = fType?.selectedItem?.toString() ?: CardItem.TYPE_BANK
        card.number = (fNumber?.text?.toString() ?: "").filter { it.isDigit() }
        card.holder = fHolder?.text?.toString()?.trim() ?: ""
        card.expiry = fExpiry?.text?.toString()?.trim() ?: ""
        card.pin = (fPin?.text?.toString() ?: "").trim()
        card.cvv = (fCvv?.text?.toString() ?: "").trim()
        card.issuer = fIssuer?.text?.toString()?.trim() ?: ""
        card.uid = fUid?.text?.toString()?.trim() ?: ""
        card.notes = fNotes?.text?.toString()?.trim() ?: ""
        if (card.name.isBlank()) {
            card.name = when {
                card.issuer.isNotBlank() -> card.issuer
                card.number.isNotBlank() -> "بطاقة •••• ${last4(card.number)}"
                else -> "بطاقة ${card.type}"
            }
        }
        if (existing == null) cards.add(0, card)
        store.save(cards)
        Toast.makeText(this, "انحفظت البطاقة", Toast.LENGTH_SHORT).show()
        showDetail(card)
    }

    // ---------- NFC ----------

    private fun enableReaderMode() {
        val adapter = nfcAdapter ?: return
        if (!adapter.isEnabled || fName == null) return
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V or
            NfcAdapter.FLAG_READER_NFC_BARCODE
        try {
            adapter.enableReaderMode(this, { tag: Tag -> onTag(tag) }, flags, null)
        } catch (e: Exception) {
            // Reader mode is best-effort; manual entry always works.
        }
    }

    private fun disableReaderMode() {
        try {
            nfcAdapter?.disableReaderMode(this)
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun onTag(tag: Tag) {
        val result = NfcCardReader.read(tag)
        runOnUiThread {
            if (fName == null) return@runOnUiThread // left the edit screen
            if (result.number.isNotEmpty()) fNumber?.setText(result.number)
            if (result.holder.isNotEmpty()) fHolder?.setText(result.holder)
            if (result.expiry.isNotEmpty()) fExpiry?.setText(result.expiry)
            if (result.issuer.isNotEmpty()) fIssuer?.setText(result.issuer)
            if (result.uid.isNotEmpty()) fUid?.setText(result.uid)
            if (result.notes.isNotEmpty()) {
                val current = fNotes?.text?.toString() ?: ""
                if (!current.contains(result.notes)) {
                    fNotes?.setText(
                        if (current.isBlank()) result.notes
                        else current + "\n" + result.notes
                    )
                }
            }
            if (result.isBankCard) {
                fType?.setSelection(CardItem.TYPES.indexOf(CardItem.TYPE_BANK))
            }
            if ((fName?.text?.toString() ?: "").isBlank() && result.issuer.isNotEmpty()) {
                fName?.setText(result.issuer)
            }
            nfcStatus?.text = result.message
        }
    }


    // ---------- in-app updates ----------
    // Checks GitHub releases for Ahmadeyad4/bataifi and downloads the
    // new Bataifi.apk inside the app, with real pause/resume: the
    // partial file stays in filesDir and resume sends a Range request
    // continuing from the saved byte count. Internet is used only for
    // this; card data never leaves the device. The serial number
    // (versionCode) grows with every release and the signing key is
    // fixed, so the update installs over the old version, no uninstall,
    // and saved cards stay.

    private fun installedVersionCode(): Long = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (e: Exception) {
        0L
    }

    private fun installedVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    private fun updateDir(): File = File(filesDir, "updates").apply { mkdirs() }

    private fun partialFile(number: Long): File =
        File(updateDir(), "Bataifi-v$number.apk.part")

    private fun completeFile(number: Long): File =
        File(updateDir(), "Bataifi-v$number.apk")

    private fun updatePrefs() = getSharedPreferences("bataifi_updates", Context.MODE_PRIVATE)

    private fun addUpdateSection(root: LinearLayout) {
        root.addView(text("🔄 التحديثات", 20f, bold = true).apply {
            setPadding(0, dp(28), 0, dp(4))
        })
        root.addView(text(
            "الرقم التسلسلي الحالي: v${installedVersionName()} " +
                "(تسلسلي ${installedVersionCode()})",
            15f
        ))
        root.addView(text(
            "الإنترنت يُستخدم بس لفحص وتنزيل التحديثات من GitHub، " +
                "وبطاقاتك ما تغادر هذا الهاتف أبداً. التحديث يثبت فوق " +
                "النسخة الحالية بدون حذف وبدون ما تضيع بطاقاتك.",
            13f
        ).apply {
            setTextColor(Color.GRAY)
            setPadding(0, dp(4), 0, 0)
        })
        val status = text("", 15f).apply {
            setTextColor(TEAL)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        updateStatusView = status
        root.addView(status)
        val progress = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        updateProgressView = progress
        root.addView(progress)
        checkUpdateBtn = button("التحقق من التحديثات") { checkForUpdate() }
        root.addView(checkUpdateBtn)
        downloadUpdateBtn = button("تنزيل التحديث") { startDownload() }
        root.addView(downloadUpdateBtn)
        pauseUpdateBtn = button("إيقاف مؤقت") { pauseDownload() }
        root.addView(pauseUpdateBtn)
        installUpdateBtn = button("تثبيت التحديث") { installDownloadedUpdate() }
        root.addView(installUpdateBtn)
        restoreSavedUpdate()
        refreshUpdateButtons()
    }

    /** After reopening the app, surface a saved partial/complete download. */
    private fun restoreSavedUpdate() {
        if (latestTag != null) return
        val prefs = updatePrefs()
        val number = prefs.getLong("number", 0L)
        if (number <= installedVersionCode()) return
        val tag = prefs.getString("tag", null) ?: return
        val url = prefs.getString("url", null) ?: return
        latestTag = tag
        latestNumber = number
        latestApkUrl = url
        latestApkSize = prefs.getLong("size", -1L)
        val complete = completeFile(number)
        val partial = partialFile(number)
        when {
            complete.exists() && complete.length() > 0 ->
                setUpdateStatus("التحديث $tag منزّل وجاهز. اضغط «تثبيت التحديث».")
            partial.exists() && partial.length() > 0 ->
                setUpdateStatus(
                    "عندك تنزيل موقّف للتحديث $tag (${percentOf(partial.length())}٪). " +
                        "اضغط «استمرار التنزيل» ويكمل من حيث وقف."
                )
            else ->
                setUpdateStatus("اكو تحديث جديد: $tag (رقمك التسلسلي الحالي ${installedVersionCode()})")
        }
    }

    private fun percentOf(done: Long): Int =
        if (latestApkSize > 0) (done * 100 / latestApkSize).toInt().coerceIn(0, 100) else 0

    private fun setUpdateStatus(s: String) {
        updateStatusView?.apply {
            text = s
            visibility = View.VISIBLE
        }
    }

    private fun refreshUpdateButtons() {
        val number = latestNumber
        val hasUpdate = latestApkUrl != null && number > installedVersionCode()
        val complete = hasUpdate && completeFile(number).let { it.exists() && it.length() > 0 }
        val partialBytes = if (hasUpdate) partialFile(number).length() else 0L
        checkUpdateBtn?.isEnabled = !checkingUpdate && !downloading
        downloadUpdateBtn?.apply {
            visibility = if (hasUpdate && !complete && !downloading) View.VISIBLE else View.GONE
            text = if (partialBytes > 0) "استمرار التنزيل" else "تنزيل التحديث"
        }
        pauseUpdateBtn?.visibility = if (downloading) View.VISIBLE else View.GONE
        installUpdateBtn?.visibility = if (complete && !downloading) View.VISIBLE else View.GONE
        updateProgressView?.apply {
            when {
                downloading -> {
                    visibility = View.VISIBLE
                    progress = percentOf(partialBytes)
                }
                hasUpdate && !complete && partialBytes > 0 -> {
                    visibility = View.VISIBLE
                    progress = percentOf(partialBytes)
                }
                else -> visibility = View.GONE
            }
        }
    }

    private fun checkForUpdate() {
        if (checkingUpdate || downloading) return
        checkingUpdate = true
        refreshUpdateButtons()
        setUpdateStatus("دا أفحص أكو تحديث جديد…")
        Thread {
            try {
                val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 15000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "Bataifi")
                }
                if (conn.responseCode != 200) throw Exception("HTTP " + conn.responseCode)
                val json = conn.inputStream.bufferedReader().use { it.readText() }
                val release = JSONObject(json)
                val tag = release.optString("tag_name")
                var apkUrl: String? = null
                var apkSize = -1L
                val assets = release.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        if (asset.optString("name") == "Bataifi.apk") {
                            apkUrl = asset.optString("browser_download_url")
                            apkSize = asset.optLong("size", -1L)
                            break
                        }
                    }
                }
                val number = tag.filter { it.isDigit() }.toLongOrNull() ?: 0L
                val current = installedVersionCode()
                runOnUiThread {
                    checkingUpdate = false
                    when {
                        apkUrl == null ->
                            setUpdateStatus("ما لكيت ملف التثبيت بالإصدار الأخير، جرّب بعد شوية.")
                        number > current -> {
                            if (number != latestNumber) {
                                // A different release than any saved partial:
                                // old partials are useless, drop them.
                                updateDir().listFiles()?.forEach { f ->
                                    if (f.name != partialFile(number).name &&
                                        f.name != completeFile(number).name
                                    ) f.delete()
                                }
                            }
                            latestTag = tag
                            latestNumber = number
                            latestApkUrl = apkUrl
                            latestApkSize = apkSize
                            updatePrefs().edit()
                                .putString("tag", tag)
                                .putLong("number", number)
                                .putString("url", apkUrl)
                                .putLong("size", apkSize)
                                .apply()
                            val complete = completeFile(number)
                            val partial = partialFile(number)
                            when {
                                complete.exists() && complete.length() > 0 ->
                                    setUpdateStatus("التحديث $tag منزّل وجاهز. اضغط «تثبيت التحديث».")
                                partial.exists() && partial.length() > 0 ->
                                    setUpdateStatus(
                                        "اكو تحديث جديد: $tag، وعندك جزء منزّل منه " +
                                            "(${percentOf(partial.length())}٪). اضغط «استمرار التنزيل»."
                                    )
                                else ->
                                    setUpdateStatus(
                                        "اكو تحديث جديد: $tag (رقمك التسلسلي الحالي $current). " +
                                            "اضغط «تنزيل التحديث»."
                                    )
                            }
                        }
                        else -> {
                            latestTag = null
                            latestNumber = 0L
                            latestApkUrl = null
                            setUpdateStatus("أنت على أحدث إصدار ✓ (الرقم التسلسلي $current)")
                        }
                    }
                    refreshUpdateButtons()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    checkingUpdate = false
                    setUpdateStatus("ما كدرت أفحص التحديث. تأكد أكو إنترنت وجرّب مرة ثانية.")
                    refreshUpdateButtons()
                }
            }
        }.start()
    }

    private fun startDownload() {
        val url = latestApkUrl ?: return
        val number = latestNumber
        if (downloading || number <= 0L) return
        downloading = true
        pauseRequested = false
        refreshUpdateButtons()
        Thread {
            val partial = partialFile(number)
            var done = if (partial.exists()) partial.length() else 0L
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Bataifi")
                    if (done > 0) setRequestProperty("Range", "bytes=$done-")
                }
                downloadConn = conn
                val code = conn.responseCode
                when {
                    code == 206 -> Unit // resuming from the saved byte count
                    code == 200 -> done = 0L // server ignored Range: start over
                    code == 416 && latestApkSize > 0 && done >= latestApkSize -> {
                        finishDownload(number)
                        return@Thread
                    }
                    else -> throw Exception("HTTP $code")
                }
                val total = when {
                    latestApkSize > 0 -> latestApkSize
                    code == 206 && conn.contentLengthLong > 0 -> done + conn.contentLengthLong
                    else -> conn.contentLengthLong
                }
                if (total > 0) latestApkSize = total
                runOnUiThread {
                    setUpdateStatus(
                        "دا أنزّل التحديث ${latestTag ?: ""}… ${percentOf(done)}٪"
                    )
                    refreshUpdateButtons()
                }
                conn.inputStream.use { input ->
                    FileOutputStream(partial, done > 0).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (pauseRequested) {
                                output.flush()
                                runOnUiThread {
                                    downloading = false
                                    setUpdateStatus(
                                        "توقف التنزيل مؤقتاً عند ${percentOf(done)}٪. " +
                                            "الجزء المنزّل محفوظ، واضغط «استمرار التنزيل» متى ما تريد."
                                    )
                                    refreshUpdateButtons()
                                }
                                return@Thread
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            val snapshot = done
                            runOnUiThread {
                                updateProgressView?.progress = percentOf(snapshot)
                                setUpdateStatus(
                                    "دا أنزّل التحديث ${latestTag ?: ""}… ${percentOf(snapshot)}٪"
                                )
                            }
                        }
                        output.flush()
                    }
                }
                if (total > 0 && done != total) {
                    // Connection dropped mid-download: keep the partial.
                    runOnUiThread {
                        downloading = false
                        setUpdateStatus(
                            "انقطع التنزيل عند ${percentOf(done)}٪. الجزء المنزّل محفوظ، " +
                                "تأكد من النت واضغط «استمرار التنزيل» ويكمل من حيث وقف."
                        )
                        refreshUpdateButtons()
                    }
                    return@Thread
                }
                finishDownload(number)
            } catch (e: Exception) {
                runOnUiThread {
                    downloading = false
                    val saved = if (partial.exists()) partial.length() else 0L
                    setUpdateStatus(
                        if (pauseRequested)
                            "توقف التنزيل مؤقتاً عند ${percentOf(saved)}٪. " +
                                "الجزء المنزّل محفوظ، واضغط «استمرار التنزيل» متى ما تريد."
                        else if (saved > 0)
                            "انقطع التنزيل عند ${percentOf(saved)}٪. الجزء المنزّل محفوظ، " +
                                "تأكد من النت واضغط «استمرار التنزيل» ويكمل من حيث وقف."
                        else
                            "ما بدأ التنزيل. تأكد أكو إنترنت وجرّب مرة ثانية."
                    )
                    refreshUpdateButtons()
                }
            }
        }.start()
    }

    private fun finishDownload(number: Long) {
        val partial = partialFile(number)
        val complete = completeFile(number)
        if (complete.exists()) complete.delete()
        if (!partial.renameTo(complete)) {
            partial.copyTo(complete, overwrite = true)
            partial.delete()
        }
        runOnUiThread {
            downloading = false
            setUpdateStatus(
                "نزل التحديث ${latestTag ?: ""} كاملاً ✓ اضغط «تثبيت التحديث»، " +
                    "يثبت فوق النسخة الحالية بدون حذف وبطاقاتك تبقى."
            )
            refreshUpdateButtons()
        }
    }

    private fun pauseDownload() {
        if (!downloading) return
        pauseRequested = true
        setUpdateStatus("دا أوقف التنزيل…")
        // Unblock a stalled read so the pause takes effect at once;
        // the partial file keeps every byte already written.
        try {
            downloadConn?.disconnect()
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            packageManager.canRequestPackageInstalls()

    private fun installDownloadedUpdate() {
        if (canInstallPackages()) {
            openInstaller()
            return
        }
        // One-time allowance for this app to install packages: explain,
        // open that exact settings screen, onResume continues.
        pendingInstall = true
        expectingExternal = true
        setUpdateStatus(
            "حتى يثبّت التحديث، اسمح لبطايفي بتثبيت التطبيقات من الشاشة اللي راح تفتح، وبعدها ارجع هنا."
        )
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            pendingInstall = false
            expectingExternal = false
            Toast.makeText(
                this,
                "افتح الإعدادات ← التطبيقات ← بطايفي ← تثبيت تطبيقات غير معروفة ← سماح، وبعدها اضغط «تثبيت التحديث» مرة ثانية.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openInstaller() {
        val file = completeFile(latestNumber)
        if (!file.exists() || file.length() == 0L) {
            setUpdateStatus("ملف التحديث ما موجود، اضغط «التحقق من التحديثات» ونزّله من جديد.")
            refreshUpdateButtons()
            return
        }
        try {
            expectingExternal = true
            val uri = Uri.parse("content://com.bataifi.updateprovider/${file.name}")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            expectingExternal = false
            Toast.makeText(this, "ما كدرت أفتح التثبيت: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ---------- small UI helpers ----------

    private fun clearEditRefs() {
        editingId = null
        fName = null; fType = null; fNumber = null; fHolder = null
        fExpiry = null; fPin = null; fCvv = null; fIssuer = null
        fNotes = null; fUid = null; nfcStatus = null
    }

    private fun cancelPendingHide() {
        hideRunnable?.let { hideHandler.removeCallbacks(it) }
        hideRunnable = null
    }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setPadding(dp(20), dp(24), dp(20), dp(24))
    }

    private fun scroll(content: View): ScrollView = ScrollView(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        addView(content)
    }

    private fun text(s: String, size: Float, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun whiteText(s: String, size: Float, bold: Boolean = false): TextView =
        text(s, size, bold).apply { setTextColor(Color.WHITE) }

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 17f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener { onClick() }
        }

    private fun field(
        parent: LinearLayout,
        label: String,
        value: String,
        inputType: Int
    ): EditText {
        parent.addView(text(label, 15f, bold = true).apply {
            setPadding(0, dp(14), 0, dp(4))
        })
        val edit = EditText(this).apply {
            setText(value)
            this.inputType = inputType
            textSize = 17f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        parent.addView(edit)
        return edit
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius.toFloat()
            setColor(color)
        }

    private fun last4(number: String): String =
        if (number.length >= 4) number.takeLast(4) else number.ifBlank { "••••" }

    private fun groupNumber(number: String): String =
        if (number.isBlank()) "بدون رقم"
        else number.chunked(4).joinToString(" ")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_UNLOCK = 1001
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/Ahmadeyad4/bataifi/releases/latest"
        private const val REVEAL_MS = 30_000L
        private val TEAL = Color.rgb(14, 90, 90)
    }
}
