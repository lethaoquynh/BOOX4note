package com.example.booxanchoredreader

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.RawInputCallback
import com.onyx.android.sdk.pen.TouchHelper
import com.onyx.android.sdk.pen.data.TouchPointList
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

// Mô hình dữ liệu cho một Ghi chú neo (Anchored Note)
data class AnchoredNote(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val normX: Float, // Tọa độ X chuẩn hóa (0.0 -> 1.0)
    val normY: Float, // Tọa độ Y chuẩn hóa (0.0 -> 1.0)
    var title: String = "",
    val strokes: MutableList<List<SimplePoint>> = mutableListOf()
)

data class SimplePoint(val x: Float, val y: Float, val pressure: Float)

class MainActivity : AppCompatActivity() {

    private lateinit var pdfImageView: ImageView
    private lateinit var pinOverlayLayout: FrameLayout
    private lateinit var tvPageInfo: TextView
    private lateinit var btnNoteList: Button

    // Thành phần Notepad & Bút BOOX
    private lateinit var notepadPanel: LinearLayout
    private lateinit var tvNoteAnchorTitle: TextView
    private lateinit var etNoteText: EditText
    private lateinit var penSurfaceView: SurfaceView
    private var touchHelper: TouchHelper? = null

    // Xử lý PDF
    private var pdfRenderer: PdfRenderer? = null
    private var fileDescriptor: ParcelFileDescriptor? = null
    private var currentPageIndex = 0
    private var currentPdfName = "default_book"

    // Quản lý danh sách điểm neo
    private val anchoredNotes = mutableListOf<AnchoredNote>()
    private var activeNote: AnchoredNote? = null
    private val gson = Gson()

    private val openPdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { loadPdfFromUri(it) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        checkPermissions()
        bindViews()
        setupOnyxPenSdk()
        setupReaderGestures()
    }

    private fun checkPermissions() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                100
            )
        }
    }

    private fun bindViews() {
        pdfImageView = findViewById(R.id.pdfImageView)
        pinOverlayLayout = findViewById(R.id.pinOverlayLayout)
        tvPageInfo = findViewById(R.id.tvPageInfo)
        btnNoteList = findViewById(R.id.btnNoteList)

        notepadPanel = findViewById(R.id.notepadPanel)
        tvNoteAnchorTitle = findViewById(R.id.tvNoteAnchorTitle)
        etNoteText = findViewById(R.id.etNoteText)
        penSurfaceView = findViewById(R.id.penSurfaceView)

        findViewById<Button>(R.id.btnOpenPdf).setOnClickListener {
            openPdfLauncher.launch(arrayOf("application/pdf"))
        }

        findViewById<Button>(R.id.btnPrevPage).setOnClickListener {
            if (currentPageIndex > 0) showPage(currentPageIndex - 1)
        }

        findViewById<Button>(R.id.btnNextPage).setOnClickListener {
            pdfRenderer?.let {
                if (currentPageIndex < it.pageCount - 1) showPage(currentPageIndex + 1)
            }
        }

        btnNoteList.setOnClickListener { showAllNotesDialog() }

        findViewById<Button>(R.id.btnClearInk).setOnClickListener {
            activeNote?.strokes?.clear()
            redrawSurfaceCanvas()
        }

        findViewById<Button>(R.id.btnCloseNote).setOnClickListener {
            closeNotepad()
        }
    }

    // 1. TÍCH HỢP ONYX PEN SDK CHO BÚT BOOX NOTE 3 (ĐỘ TRỄ THẤP)
    private fun setupOnyxPenSdk() {
        val rawInputCallback = object : RawInputCallback() {
            override fun onBeginRawDrawing(b: Boolean, touchPoint: TouchPoint) {}
            override fun onEndRawDrawing(b: Boolean, touchPoint: TouchPoint) {}
            override fun onRawDrawingTouchPointMoveReceived(touchPoint: TouchPoint) {}

            override fun onRawDrawingTouchPointListReceived(touchPointList: TouchPointList) {
                // Khi người dùng nhấc bút, SDK trả về toàn bộ tọa độ nét vừa vẽ
                val stroke = touchPointList.points.map {
                    SimplePoint(it.x, it.y, it.pressure)
                }
                activeNote?.strokes?.add(stroke)
                runOnUiThread { redrawSurfaceCanvas() }
            }

            override fun onBeginRawErasing(b: Boolean, touchPoint: TouchPoint) {}
            override fun onEndRawErasing(b: Boolean, touchPoint: TouchPoint) {}
            override fun onRawErasingTouchPointMoveReceived(touchPoint: TouchPoint) {}
            override fun onRawErasingTouchPointListReceived(touchPointList: TouchPointList) {
                // Hỗ trợ tẩy bằng đuôi bút Wacom của BOOX Note 3
                activeNote?.strokes?.clear()
                runOnUiThread { redrawSurfaceCanvas() }
            }
        }

        touchHelper = TouchHelper.create(penSurfaceView, rawInputCallback)

        penSurfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val limitRect = Rect(0, 0, penSurfaceView.width, penSurfaceView.height)
                touchHelper?.setLimitRect(limitRect, emptyList())
                    ?.setStrokeWidth(3.0f)
                    ?.openRawDrawing()
                redrawSurfaceCanvas()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                val limitRect = Rect(0, 0, width, height)
                touchHelper?.setLimitRect(limitRect, emptyList())
                redrawSurfaceCanvas()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                touchHelper?.closeRawDrawing()
            }
        })
    }

    // Vẽ lại toàn bộ nét mực vector đã lưu của ghi chú lên SurfaceView
    private fun redrawSurfaceCanvas() {
        val holder = penSurfaceView.holder
        if (!holder.surface.isValid) return

        val canvas: Canvas = holder.lockCanvas() ?: return
        try {
            // Nền trắng thuần + kẻ dòng ngang như sổ tay thật
            canvas.drawColor(Color.WHITE)
            val linePaint = Paint().apply {
                color = Color.LTGRAY
                strokeWidth = 1.5f
            }
            for (y in 60 until canvas.height step 60) {
                canvas.drawLine(20f, y.toFloat(), (canvas.width - 20).toFloat(), y.toFloat(), linePaint)
            }

            // Vẽ các nét bút đã lưu
            val inkPaint = Paint().apply {
                color = Color.BLACK
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                isAntiAlias = true
            }

            activeNote?.strokes?.forEach { stroke ->
                if (stroke.size > 1) {
                    for (i in 0 until stroke.size - 1) {
                        val p1 = stroke[i]
                        val p2 = stroke[i + 1]
                        // Hỗ trợ nét thanh đậm theo lực nhấn 4096 mức của Note 3
                        inkPaint.strokeWidth = 2.0f + (p1.pressure * 4.5f)
                        canvas.drawLine(p1.x, p1.y, p2.x, p2.y, inkPaint)
                    }
                }
            }
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    // 2. XỬ LÝ CHẠM GIỮ ĐỂ TẠO ĐIỂM NEO NGAY TẠI VỊ TRÍ CHỮ
    @SuppressLint("ClickableViewAccessibility")
    private fun setupReaderGestures() {
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                if (pdfRenderer == null) return
                val viewWidth = pinOverlayLayout.width.toFloat()
                val viewHeight = pinOverlayLayout.height.toFloat()
                if (viewWidth <= 0 || viewHeight <= 0) return

                // Tính tọa độ chuẩn hóa (tỷ lệ %) để không bị lệch khi đổi độ phân giải
                val normX = (e.x / viewWidth).coerceIn(0.02f, 0.95f)
                val normY = (e.y / viewHeight).coerceIn(0.02f, 0.95f)

                val newNote = AnchoredNote(
                    pageIndex = currentPageIndex,
                    normX = normX,
                    normY = normY,
                    title = "Ghi chú trang ${currentPageIndex + 1}"
                )
                anchoredNotes.add(newNote)
                saveNotesToLocal()
                renderPinsForCurrentPage()
                openNotepadFor(newNote)
            }
        })

        pinOverlayLayout.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    // Hiển thị các biểu tượng ghim (Pin) tại đúng vị trí đã neo trên trang hiện tại
    private fun renderPinsForCurrentPage() {
        pinOverlayLayout.removeAllViews()
        btnNoteList.text = "DS Ghi chú (${anchoredNotes.size})"

        pinOverlayLayout.post {
            val w = pinOverlayLayout.width
            val h = pinOverlayLayout.height
            val pageNotes = anchoredNotes.filter { it.pageIndex == currentPageIndex }

            pageNotes.forEachIndexed { index, note ->
                val pinView = TextView(this).apply {
                    text = "📌 #${index + 1}"
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.BLACK)
                    setPadding(12, 6, 12, 6)
                    setOnClickListener { openNotepadFor(note) }
                }

                val params = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    leftMargin = (note.normX * w).toInt()
                    topMargin = (note.normY * h).toInt()
                }
                pinOverlayLayout.addView(pinView, params)
            }
        }
    }

    private fun openNotepadFor(note: AnchoredNote) {
        activeNote = note
        etNoteText.setText(note.title)
        val pctX = (note.normX * 100).toInt()
        val pctY = (note.normY * 100).toInt()
        tvNoteAnchorTitle.text = "Neo tại Trang ${note.pageIndex + 1} (Vị trí: $pctX%, $pctY%)"

        notepadPanel.visibility = View.VISIBLE
        touchHelper?.setRawDrawingEnabled(true)
        redrawSurfaceCanvas()
    }

    private fun closeNotepad() {
        activeNote?.let {
            val inputTitle = etNoteText.text.toString().trim()
            if (inputTitle.isNotEmpty()) it.title = inputTitle
        }
        touchHelper?.setRawDrawingEnabled(false)
        notepadPanel.visibility = View.GONE
        saveNotesToLocal()
        renderPinsForCurrentPage()
        // Làm tươi màn hình E-Ink để xóa bóng mờ (Ghosting) sau khi đóng Notepad
        EpdController.invalidate(window.decorView, EpdController.UpdateMode.GC)
    }

    // 3. MỞ VÀ HIỂN THỊ FILE PDF
    private fun loadPdfFromUri(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}

        currentPdfName = uri.lastPathSegment?.replace("[^a-zA-Z0-9]".toRegex(), "_") ?: "book"
        loadNotesFromLocal()

        // Copy tạm vào cache để PdfRenderer đọc ổn định trên Android 10
        val tempFile = File(cacheDir, "current_reading.pdf")
        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output -> input.copyTo(output) }
        }

        pdfRenderer?.close()
        fileDescriptor?.close()

        fileDescriptor = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
        pdfRenderer = PdfRenderer(fileDescriptor!!)
        showPage(0)
    }

    private fun showPage(index: Int) {
        val renderer = pdfRenderer ?: return
        if (index < 0 || index >= renderer.pageCount) return

        currentPageIndex = index
        val page = renderer.openPage(index)

        // Render độ phân giải cao phù hợp màn hình 227 DPI của BOOX Note 3
        val scale = 2
        val bitmap = Bitmap.createBitmap(page.width * scale, page.height * scale, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.PageRenderMode.FOR_DISPLAY)
        page.close()

        pdfImageView.setImageBitmap(bitmap)
        tvPageInfo.text = "Trang ${index + 1}/${renderer.pageCount}"
        renderPinsForCurrentPage()
    }

    // 4. DANH SÁCH TRUY XUẤT NGƯỢC TỪ NOTEPAD VỀ VỊ TRÍ SÁCH
    private fun showAllNotesDialog() {
        if (anchoredNotes.isEmpty()) {
            Toast.makeText(this, "Chưa có ghi chú neo nào trong sách này.", Toast.LENGTH_SHORT).show()
            return
        }

        val items = anchoredNotes.map {
            "Trang ${it.pageIndex + 1}: ${it.title} (${it.strokes.size} nét bút)"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Danh sách Ghi chú đã neo")
            .setItems(items) { _, which ->
                val selected = anchoredNotes[which]
                if (selected.pageIndex != currentPageIndex) {
                    showPage(selected.pageIndex)
                }
                openNotepadFor(selected)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    // Lưu trữ cục bộ vào bộ nhớ máy dưới dạng JSON
    private fun saveNotesToLocal() {
        val file = File(filesDir, "${currentPdfName}_notes.json")
        file.writeText(gson.toJson(anchoredNotes))
    }

    private fun loadNotesFromLocal() {
        anchoredNotes.clear()
        val file = File(filesDir, "${currentPdfName}_notes.json")
        if (file.exists()) {
            val type = object : TypeToken<MutableList<AnchoredNote>>() {}.type
            val loaded: MutableList<AnchoredNote> = gson.fromJson(file.readText(), type)
            anchoredNotes.addAll(loaded)
        }
    }

    override fun onPause() {
        super.onPause()
        touchHelper?.setRawDrawingEnabled(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        touchHelper?.closeRawDrawing()
        pdfRenderer?.close()
        fileDescriptor?.close()
    }
}
