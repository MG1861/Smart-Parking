package com.example.smartparking

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.example.smartparking.databinding.FragmentMapBinding
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.OnMapReadyCallback
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ktx.firestore
import com.google.firebase.ktx.Firebase

class MapFragment : Fragment(), OnMapReadyCallback {

    private var _binding: FragmentMapBinding? = null
    private val binding get() = _binding!!

    private lateinit var googleMap: GoogleMap
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db   by lazy { Firebase.firestore }

    private var userRole: String = "user"
    private val markersMap = mutableMapOf<String, Marker>()

    override fun onCreateView(inflater: LayoutInflater, container: android.view.ViewGroup?, savedInstanceState: Bundle?) =
        FragmentMapBinding.inflate(inflater, container, false).also { _binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val mapFrag = childFragmentManager.findFragmentById(R.id.mapFragment) as SupportMapFragment
        mapFrag.getMapAsync(this)
        setupSearch()
    }

    private fun setupSearch() {
        binding.etSearch.setOnEditorActionListener { v, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch(binding.etSearch.text.toString())
                true
            } else false
        }
        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { if (s.isNullOrEmpty()) loadParkingLots() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
    }

    private fun performSearch(query: String) {
        if (query.isEmpty()) return
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.etSearch.windowToken, 0)
        db.collection("parkingLots").get().addOnSuccessListener { snaps ->
            val match = snaps.documents.find { (it.getString("name") ?: "").contains(query, ignoreCase = true) }
            if (match != null) {
                val pos = LatLng(match.getDouble("centerLat") ?: 0.0, match.getDouble("centerLng") ?: 0.0)
                googleMap.animateCamera(CameraUpdateFactory.newLatLngZoom(pos, 18f))
                markersMap[match.id]?.let { showParkingLotDetails(match.id, it) }
            } else Toast.makeText(context, "Parcarea '$query' nu a fost găsită.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onMapReady(map: GoogleMap) {
        googleMap = map
        auth.currentUser?.uid?.let { uid ->
            db.collection("users").document(uid).get().addOnSuccessListener { doc ->
                userRole = doc.getString("role") ?: "user"
                setupMapInteractions(); loadParkingLots()
            }
        } ?: run { setupMapInteractions(); loadParkingLots() }
    }

    private fun setupMapInteractions() {
        googleMap.setOnMapLongClickListener { latLng -> showAddParkingBottomSheet(latLng) }
        googleMap.setOnMarkerClickListener { marker ->
            (marker.tag as? String)?.let { showParkingLotDetails(it, marker); true } ?: false
        }
    }

    private fun loadParkingLots() {
        googleMap.clear(); markersMap.clear()
        db.collection("parkingLots").get().addOnSuccessListener { lotSnaps ->
            lotSnaps.forEach { lotDoc ->
                val lotId = lotDoc.id
                val lotName = lotDoc.getString("name") ?: "Parcare"
                val status = lotDoc.getString("status") ?: "approved"
                val createdBy = lotDoc.getString("createdBy") ?: ""
                val lat = lotDoc.getDouble("centerLat") ?: return@forEach
                val lng = lotDoc.getDouble("centerLng") ?: return@forEach

                if (userRole == "admin" || status == "approved" || createdBy == auth.currentUser?.uid) {
                    db.collection("parkingLots").document(lotId).collection("spots").get().addOnSuccessListener { spots ->
                        val total = spots.size()
                        val free = spots.count { it.getBoolean("isFree") == true }
                        val marker = googleMap.addMarker(MarkerOptions().position(LatLng(lat, lng)).icon(BitmapDescriptorFactory.fromBitmap(createLotMarker(lotName, free, total, status == "pending"))))
                        marker?.tag = lotId; markersMap[lotId] = marker!!
                    }
                }
            }
        }
    }

    private fun createLotMarker(name: String, free: Int, total: Int, isPending: Boolean): Bitmap {
        val w = 180; val h = 100
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = when { isPending -> Color.GRAY; free > 0 -> Color.parseColor("#4CAF50"); else -> Color.parseColor("#F44336") }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 20f, 20f, p)
        p.color = Color.WHITE; p.textSize = 32f; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
        canvas.drawText(if (isPending) "PENDING" else "$free / $total", w / 2f, h / 2f + 12f, p)
        return b
    }

    private fun showParkingLotDetails(lotId: String, marker: Marker) {
        val dialog = BottomSheetDialog(requireContext())
        val view = layoutInflater.inflate(R.layout.bottom_sheet_parking, null)
        db.collection("parkingLots").document(lotId).get().addOnSuccessListener { lotDoc ->
            val lotName = lotDoc.getString("name") ?: "Parcare"
            val status = lotDoc.getString("status") ?: "approved"
            view.findViewById<TextView>(R.id.tvParkingName).text = lotName
            
            val rbAverage = view.findViewById<RatingBar>(R.id.rbAverage)
            val tvRatingCount = view.findViewById<TextView>(R.id.tvRatingCount)
            tvRatingCount.textSize = 10f
            
            db.collection("parkingLots").document(lotId).collection("reviews").get().addOnSuccessListener { reviewSnaps ->
                val count = reviewSnaps.size()
                if (count > 0) {
                    val average = reviewSnaps.documents.map { it.getDouble("rating") ?: 0.0 }.average()
                    rbAverage.rating = average.toFloat()
                    tvRatingCount.text = "($count reviews)"
                } else {
                    rbAverage.rating = 0f
                    tvRatingCount.text = "(0 reviews)"
                }
            }

            val btnReserve = view.findViewById<Button>(R.id.btnReserve)
            if (status == "pending") { btnReserve.isEnabled = false; btnReserve.text = "Cerere în analiză" }
            else { btnReserve.text = "ALEGE UN LOC"; btnReserve.setOnClickListener { showSpotPickerBottomSheet(lotId, lotName); dialog.dismiss() } }
            view.findViewById<Button>(R.id.btnNavigate).setOnClickListener { navigateTo(marker.position); dialog.dismiss() }
            
            view.findViewById<Button>(R.id.btnViewReviews).setOnClickListener {
                showAllReviewsBottomSheet(lotId, lotName)
                dialog.dismiss()
            }

            if (userRole == "admin") {
                view.findViewById<Button>(R.id.btnAdmin).apply { visibility = View.VISIBLE; setOnClickListener { showAdminBottomSheet(lotId, lotName, status); dialog.dismiss() } }
            }
        }
        dialog.setContentView(view); dialog.show()
    }

    private fun showAllReviewsBottomSheet(lotId: String, lotName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("REVIEWS: $lotName", titleSize = 28f)
        val scroll = ScrollView(context); val content = LinearLayout(context).apply { 
            orientation = LinearLayout.VERTICAL 
            setPadding(0, 0, 0, 40)
        }
        
        db.collection("parkingLots").document(lotId).collection("reviews")
            .orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING)
            .get().addOnSuccessListener { snaps ->
            if (snaps.isEmpty) {
                content.addView(TextView(context).apply { text = "Nu există review-uri."; setPadding(0, 20, 0, 20) })
            } else {
                snaps.documents.forEach { doc ->
                    val rating = doc.getDouble("rating") ?: 0.0
                    val comment = doc.getString("comment") ?: ""
                    val userId = doc.getString("userId") ?: ""
                    
                    val reviewItem = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, 20, 0, 20)
                        layoutParams = LinearLayout.LayoutParams(-1, -2)
                    }

                    val nameTv = TextView(context).apply {
                        text = "Se încarcă..."
                        textSize = 10.sp
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#212121"))
                    }
                    reviewItem.addView(nameTv)

                    db.collection("users").document(userId).get().addOnSuccessListener { userDoc ->
                        nameTv.text = userDoc.getString("fullName") ?: "Utilizator Anonim"
                    }

                    val rb = RatingBar(context, null, android.R.attr.ratingBarStyleSmall).apply {
                        numStars = 5
                        max = 5
                        stepSize = 1.0f
                        this.rating = rating.toFloat()
                        setIsIndicator(true)
                        progressTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#FFC107"))
                        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 4, 0, 4) }
                    }
                    reviewItem.addView(rb)

                    val commentTv = TextView(context).apply {
                        text = comment
                        textSize = 9.sp
                        setTextColor(Color.parseColor("#424242"))
                    }
                    reviewItem.addView(commentTv)

                    reviewItem.addView(View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(-1, 1).apply { setMargins(0, 15, 0, 0) }
                        setBackgroundColor(Color.parseColor("#EEEEEE"))
                    })

                    content.addView(reviewItem)
                }
            }
            scroll.addView(content); view.addView(scroll); dialog.setContentView(view); dialog.show()
        }
    }

    private fun showSpotPickerBottomSheet(lotId: String, lotName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("ALEGE UN LOC: $lotName")
        val scroll = ScrollView(context); val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        db.collection("parkingLots").document(lotId).collection("spots").get().addOnSuccessListener { snaps ->
            snaps.documents.sortedBy { it.getString("label")?.toIntOrNull() ?: Int.MAX_VALUE }.forEach { spot ->
                val label = spot.getString("label") ?: "Loc"
                val free = spot.getBoolean("isFree") ?: false
                val resBy = spot.getString("reservedBy") ?: ""
                val color = when { resBy == auth.currentUser?.uid -> "#2196F3"; free -> "#4CAF50"; else -> "#F44336" }
                val text = when { resBy == auth.currentUser?.uid -> "Loc $label (Rezervat de tine)"; free -> "Loc $label (Liber)"; else -> "Loc $label (Ocupat)" }
                val btn = createAdminButton(text, color)
                if (!free && resBy != auth.currentUser?.uid) { btn.isEnabled = false; btn.alpha = 0.5f }
                btn.setOnClickListener {
                    if (resBy == auth.currentUser?.uid) { showConfirmReleaseBottomSheet(lotId, spot.id, label, lotId) }
                    else if (free) { reserveSpot(lotId, spot.id) }
                    dialog.dismiss()
                }
                content.addView(btn)
            }
            scroll.addView(content); view.addView(scroll); dialog.setContentView(view); dialog.show()
        }
    }

    private fun showConfirmReleaseBottomSheet(lotId: String, spotId: String, label: String, lotRealId: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("ELIBEREAZĂ LOCUL $label")
        view.addView(TextView(context).apply { text = "Dorești să eliberezi acest loc? Vei primi 5 lei înapoi."; setPadding(0, 0, 0, 40) })
        view.addView(createAdminButton("DA, ELIBEREAZĂ", "#2196F3").apply { setOnClickListener { cancelReservation(lotId, spotId); showReviewBottomSheet(lotRealId); dialog.dismiss() } })
        view.addView(createAdminButton("NU, PĂSTREAZĂ", "#BDBDBD").apply { setOnClickListener { dialog.dismiss() } })
        dialog.setContentView(view); dialog.show()
    }

    private fun showReviewBottomSheet(lotId: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = layoutInflater.inflate(R.layout.bottom_sheet_review, null)
        val rb = view.findViewById<RatingBar>(R.id.ratingBar)
        val et = view.findViewById<EditText>(R.id.etComment)
        view.findViewById<Button>(R.id.btnSubmitReview).setOnClickListener {
            val review = mapOf("rating" to rb.rating, "comment" to et.text.toString(), "userId" to auth.currentUser?.uid, "timestamp" to com.google.firebase.Timestamp.now())
            db.collection("parkingLots").document(lotId).collection("reviews").add(review).addOnSuccessListener {
                Toast.makeText(context, "Mulțumim pentru review!", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.setContentView(view); dialog.show()
    }

    private fun showAdminBottomSheet(lotId: String, lotName: String, status: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("ADMINISTRARE: $lotName")
        if (status == "pending") view.addView(createAdminButton("APROBĂ PARCAREA", "#4CAF50").apply { setOnClickListener { approveParkingLot(lotId); dialog.dismiss() } })
        view.addView(createAdminButton("ADAUGĂ LOCURI NOI", "#2196F3").apply { setOnClickListener { showAddMoreSpotsBottomSheet(lotId, lotName); dialog.dismiss() } })
        view.addView(createAdminButton("ȘTERGE LOCURI SPECIFICE", "#FF9800").apply { setOnClickListener { showDeleteSpotsBottomSheet(lotId, lotName); dialog.dismiss() } })
        view.addView(createAdminButton("ȘTERGE ÎNTREAGA PARCARE", "#F44336").apply { setOnClickListener { showConfirmDeleteLotBottomSheet(lotId, lotName); dialog.dismiss() } })
        dialog.setContentView(view); dialog.show()
    }

    private fun createBaseBottomSheetView(title: String, titleSize: Float = 20f) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; setPadding(60, 40, 60, 60); background = resources.getDrawable(R.drawable.bottom_sheet_background, null)
        addView(TextView(context).apply { text = title; textSize = titleSize; setTypeface(null, Typeface.BOLD); setPadding(0, 0, 0, 40) })
    }

    private fun createAdminButton(t: String, c: String) = Button(requireContext()).apply {
        text = t; backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(c))
        setTextColor(Color.WHITE); layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 20) }
    }

    private fun showAddMoreSpotsBottomSheet(lotId: String, lotName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("EXTINDE: $lotName")
        val input = EditText(requireContext()).apply { hint = "Număr de locuri noi"; inputType = 2; setPadding(20, 40, 20, 40) }
        view.addView(input)
        view.addView(createAdminButton("CONFIRMĂ ADĂUGAREA", "#4CAF50").apply { setOnClickListener {
            input.text.toString().toIntOrNull()?.let { if (it > 0) { addNewSpotsToLot(lotId, it); dialog.dismiss() } }
        } })
        dialog.setContentView(view); dialog.show()
    }

    private fun showDeleteSpotsBottomSheet(lotId: String, lotName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("ȘTERGE LOC DIN: $lotName")
        val scroll = ScrollView(context); val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        db.collection("parkingLots").document(lotId).collection("spots").get().addOnSuccessListener { snaps ->
            snaps.documents.sortedBy { it.getString("label")?.toIntOrNull() ?: Int.MAX_VALUE }.forEach { spot ->
                content.addView(createAdminButton("ȘTERGE LOCUL ${spot.getString("label")}", "#FF9800").apply { setOnClickListener {
                    db.collection("parkingLots").document(lotId).collection("spots").document(spot.id).delete().addOnSuccessListener { loadParkingLots(); dialog.dismiss() }
                } })
            }
            scroll.addView(content); view.addView(scroll); dialog.setContentView(view); dialog.show()
        }
    }

    private fun showConfirmDeleteLotBottomSheet(lotId: String, lotName: String) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("CONFIRMARE ȘTERGERE")
        view.addView(TextView(context).apply { text = "Sigur ștergi parcare '$lotName'?"; textSize = 16.sp; setPadding(0, 0, 0, 40) })
        view.addView(createAdminButton("DA, ȘTERGE TOT", "#F44336").apply { setOnClickListener { deleteParkingLot(lotId); dialog.dismiss() } })
        view.addView(createAdminButton("NU, ANULEAZĂ", "#BDBDBD").apply { setOnClickListener { dialog.dismiss() } })
        dialog.setContentView(view); dialog.show()
    }

    private fun showAddParkingBottomSheet(latLng: LatLng) {
        val dialog = BottomSheetDialog(requireContext())
        val view = createBaseBottomSheetView("ADĂUGARE PARCARE")
        val nInput = EditText(context).apply { hint = "Nume Parcare"; setPadding(20, 20, 20, 20) }
        val cInput = EditText(context).apply { hint = "Număr locuri"; inputType = 2; setPadding(20, 20, 20, 40) }
        view.addView(nInput); view.addView(cInput)
        view.addView(createAdminButton("TRIMITE CEREREA", "#4CAF50").apply { setOnClickListener {
            if (nInput.text.isNotEmpty()) { addNewParkingLot(nInput.text.toString(), latLng, cInput.text.toString().toIntOrNull() ?: 1); dialog.dismiss() }
        } })
        dialog.setContentView(view); dialog.show()
    }

    private val Int.sp: Float get() = this * resources.displayMetrics.scaledDensity

    private fun addNewSpotsToLot(lotId: String, count: Int) {
        db.collection("parkingLots").document(lotId).get().addOnSuccessListener { lot ->
            db.collection("parkingLots").document(lotId).collection("spots").get().addOnSuccessListener { snaps ->
                val batch = db.batch(); val cur = snaps.size()
                for (i in 1..count) batch.set(db.collection("parkingLots").document(lotId).collection("spots").document(), hashMapOf("latitude" to lot.getDouble("centerLat"), "longitude" to lot.getDouble("centerLng"), "isFree" to true, "label" to (cur + i).toString()))
                batch.commit().addOnSuccessListener { loadParkingLots() }
            }
        }
    }

    private fun reserveSpot(lotId: String, spotId: String) {
        val uRef = db.collection("users").document(auth.currentUser!!.uid)
        db.runTransaction { tx ->
            val bal = tx.get(uRef).getDouble("balance") ?: 0.0
            if (bal < 5.0) throw Exception("Fonduri insuficiente")
            tx.update(uRef, "balance", bal - 5.0)
            tx.update(db.collection("parkingLots").document(lotId).collection("spots").document(spotId), mapOf("isFree" to false, "reservedBy" to auth.currentUser!!.uid))
        }.addOnSuccessListener { loadParkingLots() }.addOnFailureListener { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
    }

    private fun cancelReservation(lotId: String, spotId: String) {
        val uRef = db.collection("users").document(auth.currentUser!!.uid)
        db.runTransaction { tx ->
            tx.update(uRef, "balance", (tx.get(uRef).getDouble("balance") ?: 0.0) + 5.0)
            tx.update(db.collection("parkingLots").document(lotId).collection("spots").document(spotId), mapOf("isFree" to true, "reservedBy" to ""))
        }.addOnSuccessListener { loadParkingLots() }
    }

    private fun approveParkingLot(lotId: String) { db.collection("parkingLots").document(lotId).update("status", "approved").addOnSuccessListener { loadParkingLots() } }
    private fun deleteParkingLot(lotId: String) { db.collection("parkingLots").document(lotId).delete().addOnSuccessListener { loadParkingLots() } }
    private fun navigateTo(p: LatLng) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${p.latitude},${p.longitude}")).apply { setPackage("com.google.android.apps.maps") }) }

    private fun addNewParkingLot(name: String, latLng: LatLng, count: Int) {
        val lot = hashMapOf("name" to name, "centerLat" to latLng.latitude, "centerLng" to latLng.longitude, "status" to (if (userRole == "admin") "approved" else "pending"), "createdBy" to auth.currentUser?.uid)
        db.collection("parkingLots").add(lot).addOnSuccessListener { ref ->
            val batch = db.batch()
            for (i in 1..count) batch.set(ref.collection("spots").document(), hashMapOf("latitude" to latLng.latitude, "longitude" to latLng.longitude, "isFree" to true, "label" to i.toString()))
            batch.commit().addOnSuccessListener { loadParkingLots() }
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _binding = null }
}
