package com.avathon.routebook.data.remote

import java.time.Instant

/** 12 stops for "today" with realistic Indian names and addresses. */
object SeedData {

    fun stops(): List<StopDto> {
        val now = Instant.now().toString()
        fun stop(
            seq: Int, id: String, name: String, phone: String,
            address: String, city: String, pin: String, parcels: Int, note: String?,
        ) = StopDto(
            id = id, sequence = seq, customerName = name, phone = phone,
            addressLine = address, city = city, postcode = pin, parcels = parcels,
            note = note, status = "PENDING", updatedAt = now,
        )

        return listOf(
            stop(1, "stp_1001", "Aarav Sharma", "+91 98100 11223", "Flat 12B, Prateek Stylome, Sector 45", "Noida", "201303", 1, "Call on arrival"),
            stop(2, "stp_1002", "Priya Nair", "+91 99400 55667", "No. 7, 2nd Cross, Indiranagar", "Bengaluru", "560038", 2, "Leave with security if not home"),
            stop(3, "stp_1003", "Rohan Mehta", "+91 98200 33445", "A-304, Hiranandani Gardens, Powai", "Mumbai", "400076", 1, null),
            stop(4, "stp_1004", "Ananya Iyer", "+91 90030 77889", "House 22, Jubilee Hills Road No. 10", "Hyderabad", "500033", 3, "Fragile"),
            stop(5, "stp_1005", "Vikram Singh", "+91 98730 99001", "RZ-45, Palam Colony", "New Delhi", "110045", 1, null),
            stop(6, "stp_1006", "Sneha Reddy", "+91 94900 22113", "Plot 88, Gachibowli", "Hyderabad", "500032", 2, "Gate code 4321"),
            stop(7, "stp_1007", "Kabir Khan", "+91 98910 44556", "14/3, Park Street", "Kolkata", "700016", 1, "Office reception"),
            stop(8, "stp_1008", "Meera Joshi", "+91 97020 66778", "B-9, Koregaon Park Lane 5", "Pune", "411001", 2, null),
            stop(9, "stp_1009", "Arjun Pillai", "+91 98840 88990", "32, Besant Nagar, 3rd Avenue", "Chennai", "600090", 1, "Ring twice"),
            stop(10, "stp_1010", "Isha Gupta", "+91 99710 12345", "C-112, Vaishali Nagar", "Jaipur", "302021", 4, "Heavy parcel"),
            stop(11, "stp_1011", "Aditya Rao", "+91 90080 54321", "No. 19, JP Nagar 6th Phase", "Bengaluru", "560078", 1, null),
            stop(12, "stp_1012", "Fatima Shaikh", "+91 98690 76543", "Flat 501, Adarsh Nagar, Worli", "Mumbai", "400030", 2, "Deliver before 6pm"),
        )
    }

    fun nowIso(): String = Instant.now().toString()
}
