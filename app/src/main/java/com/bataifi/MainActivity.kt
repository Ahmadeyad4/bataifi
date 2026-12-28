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
import android.nfc.Tag
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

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
        if (!expectingUnlock) {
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
        private const val REVEAL_MS = 30_000L
        private val TEAL = Color.rgb(14, 90, 90)
    }
}
