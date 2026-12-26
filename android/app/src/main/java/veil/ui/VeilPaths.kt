// Generated from Veil SVG 24 units. Keep IDs stable.
package veil.ui

internal data class VeilStroke(val d: String, val filled: Boolean, val stroke: Boolean, val opacity: Float, val rotation: Float, val dash: Boolean)

internal fun strokes(id: String): List<VeilStroke> = when (id.firstOrNull()) {
    'B' -> base(id)
    'F' -> forge(id)
    'I' -> image(id)
    else -> error("Unknown Veil icon $id")
}

private fun base(id: String): List<VeilStroke> = when (id) {
    "B001" -> listOf(
        VeilStroke("M3 10q0-1.7 1.35-2.7L10 3.1q2-1.55 4 0l5.65 4.2Q21 8.3 21 10v7.7q0 3.3-3.3 3.3H15v-5.1q0-1.9-1.9-1.9h-2.2Q9 14 9 15.9V21H6.3Q3 21 3 17.7Z", false, true, 1.0f, 0f, false),
    )
    "B002" -> listOf(
        VeilStroke("M5.4 3.0H7.799999999999999Q10.2 3.0 10.2 5.4V7.799999999999999Q10.2 10.2 7.799999999999999 10.2H5.4Q3.0 10.2 3.0 7.799999999999999V5.4Q3.0 3.0 5.4 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.2 3.0H18.6Q21.0 3.0 21.0 5.4V7.799999999999999Q21.0 10.2 18.6 10.2H16.2Q13.8 10.2 13.8 7.799999999999999V5.4Q13.8 3.0 16.2 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.4 13.8H7.799999999999999Q10.2 13.8 10.2 16.2V18.6Q10.2 21.0 7.799999999999999 21.0H5.4Q3.0 21.0 3.0 18.6V16.2Q3.0 13.8 5.4 13.8Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.2 13.8H18.6Q21.0 13.8 21.0 16.2V18.6Q21.0 21.0 18.6 21.0H16.2Q13.8 21.0 13.8 18.6V16.2Q13.8 13.8 16.2 13.8Z", false, true, 1.0f, 0f, false),
    )
    "B003" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16 8l-2.35 5.65L8 16l2.35-5.65L16 8Z", false, true, 1.0f, 0f, false),
    )
    "B004" -> listOf(
        VeilStroke("M2.5 13.5 5.2 5q.6-1.8 2.6-1.8h8.4q2 0 2.6 1.8l2.7 8.5v4q0 3-3 3h-13q-3 0-3-3ZM2.8 13h5.4a3.8 3.8 0 0 0 7.6 0h5.4", false, true, 1.0f, 0f, false),
    )
    "B005" -> listOf(
        VeilStroke("M3.3 7.5Q2 6.8 3.3 6.1L11 2.6q1-.5 2 0l7.7 3.5q1.3.7 0 1.4L13 11q-1 .5-2 0ZM2.7 12.2l8.3 3.9q1 .5 2 0l8.3-3.9M2.7 17.4l8.3 3.9q1 .5 2 0l8.3-3.9", false, true, 1.0f, 0f, false),
    )
    "B006" -> listOf(
        VeilStroke("M2.8500000000000005 10.55a7.7 7.7 0 1 0 15.4 0a7.7 7.7 0 1 0 -15.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.3 16.3l4.9 4.9", false, true, 1.0f, 0f, false),
    )
    "B007" -> listOf(
        VeilStroke("M3.2 5.5h17.6M3.2 12H16M3.2 18.5h17.6", false, true, 1.0f, 0f, false),
    )
    "B008" -> listOf(
        VeilStroke("M2.65 5.3a1.35 1.35 0 1 0 2.7 0a1.35 1.35 0 1 0 -2.7 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M2.65 12.0a1.35 1.35 0 1 0 2.7 0a1.35 1.35 0 1 0 -2.7 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M2.65 18.7a1.35 1.35 0 1 0 2.7 0a1.35 1.35 0 1 0 -2.7 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M8.7 5.3H21M8.7 12H21M8.7 18.7H21", false, true, 1.0f, 0f, false),
    )
    "B009" -> listOf(
        VeilStroke("M6.5 3.5H17.5Q21.5 3.5 21.5 7.5V16.5Q21.5 20.5 17.5 20.5H6.5Q2.5 20.5 2.5 16.5V7.5Q2.5 3.5 6.5 3.5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9 4v16m6-16v11", false, true, 1.0f, 0f, false),
    )
    "B010" -> listOf(
        VeilStroke("M5.4 3.0H18.6Q21.0 3.0 21.0 5.4V7.6Q21.0 10.0 18.6 10.0H5.4Q3.0 10.0 3.0 7.6V5.4Q3.0 3.0 5.4 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.4 14.0H18.6Q21.0 14.0 21.0 16.4V18.6Q21.0 21.0 18.6 21.0H5.4Q3.0 21.0 3.0 18.6V16.4Q3.0 14.0 5.4 14.0Z", false, true, 1.0f, 0f, false),
    )
    "B011" -> listOf(
        VeilStroke("M6.5 3.6H17.5Q21.5 3.6 21.5 7.6V16.400000000000002Q21.5 20.400000000000002 17.5 20.400000000000002H6.5Q2.5 20.400000000000002 2.5 16.400000000000002V7.6Q2.5 3.6 6.5 3.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9 4v16", false, true, 1.0f, 0f, false),
    )
    "B012" -> listOf(
        VeilStroke("M7.1 3.0H16.900000000000002Q21.400000000000002 3.0 21.400000000000002 7.5V16.5Q21.400000000000002 21.0 16.900000000000002 21.0H7.1Q2.6 21.0 2.6 16.5V7.5Q2.6 3.0 7.1 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3 10h18m-8 0v10.7", false, true, 1.0f, 0f, false),
    )
    "B013" -> listOf(
        VeilStroke("M3 6.2 9 3l6 3 6-3v14.8L15 21l-6-3-6 3V6.2ZM9 3v15m6-12v15", false, true, 1.0f, 0f, false),
    )
    "B014" -> listOf(
        VeilStroke("M19.7 10.1c0 5-5.2 9.8-7.2 11.2a.8.8 0 0 1-1 0C9.5 19.9 4.3 15 4.3 10.1a7.7 7.7 0 1 1 15.4 0ZM15 10a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z", false, true, 1.0f, 0f, false),
    )
    "B015" -> listOf(
        VeilStroke("M4.65 12.0a7.35 7.35 0 1 0 14.7 0a7.35 7.35 0 1 0 -14.7 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9.5 12.0a2.5 2.5 0 1 0 5.0 0a2.5 2.5 0 1 0 -5.0 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M12 2v2.5M2 12h2.5M12 22v-2.5M22 12h-2.5", false, true, 1.0f, 0f, false),
    )
    "B016" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.8 12h18.4M12 2.8c-5.3 4.4-5.3 14 0 18.4 5.3-4.4 5.3-14 0-18.4Z", false, true, 1.0f, 0f, false),
    )
    "B017" -> listOf(
        VeilStroke("M2.8000000000000003 5.2a2.4 2.4 0 1 0 4.8 0a2.4 2.4 0 1 0 -4.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.400000000000002 18.8a2.4 2.4 0 1 0 4.8 0a2.4 2.4 0 1 0 -4.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.6 5.2h9.6a3.4 3.4 0 0 1 0 6.8H6.8a3.4 3.4 0 0 0 0 6.8h9.6", false, true, 1.0f, 0f, false),
    )
    "B018" -> listOf(
        VeilStroke("M3.5 4.3q-.3-1.2 1-.9l15.7 6.5q1.8.8 0 1.5l-6.4 2.1-2.3 6.8q-.6 1.7-1.4 0Z", false, true, 1.0f, 0f, false),
    )
    "B019" -> listOf(
        VeilStroke("M9 5.5 15.1 11.3Q15.85 12 15.1 12.7L9 18.5", false, true, 1.0f, 180f, false),
    )
    "B020" -> listOf(
        VeilStroke("M9 5.5 15.1 11.3Q15.85 12 15.1 12.7L9 18.5", false, true, 1.0f, 0f, false),
    )
    "B021" -> listOf(
        VeilStroke("M9 5.5 15.1 11.3Q15.85 12 15.1 12.7L9 18.5", false, true, 1.0f, -90f, false),
    )
    "B022" -> listOf(
        VeilStroke("M9 5.5 15.1 11.3Q15.85 12 15.1 12.7L9 18.5", false, true, 1.0f, 90f, false),
    )
    "B023" -> listOf(
        VeilStroke("M3.5 12h17M14 5.5l6 5.8q.75.7 0 1.4l-6 5.8", false, true, 1.0f, 180f, false),
    )
    "B024" -> listOf(
        VeilStroke("M3.5 12h17M14 5.5l6 5.8q.75.7 0 1.4l-6 5.8", false, true, 1.0f, 0f, false),
    )
    "B025" -> listOf(
        VeilStroke("M3.5 12h17M14 5.5l6 5.8q.75.7 0 1.4l-6 5.8", false, true, 1.0f, -90f, false),
    )
    "B026" -> listOf(
        VeilStroke("M3.5 12h17M14 5.5l6 5.8q.75.7 0 1.4l-6 5.8", false, true, 1.0f, 90f, false),
    )
    "B027" -> listOf(
        VeilStroke("M5 19 19 5M6.4 5H19v12.6", false, true, 1.0f, 0f, false),
    )
    "B028" -> listOf(
        VeilStroke("M20.5 4.6V12Q20.5 15 17.5 15H4m5.5-6L3.4 15l6.1 6", false, true, 1.0f, 0f, false),
    )
    "B029" -> listOf(
        VeilStroke("M20 4v5h-5M4 20v-5h5M20 9A8.6 8.6 0 0 0 4 9m0 6a8.6 8.6 0 0 0 16 0", false, true, 1.0f, 0f, false),
    )
    "B030" -> listOf(
        VeilStroke("M9 4 3 9.5 9 15M3.6 9.5H15a6 6 0 0 1 6 6v4.4", false, true, 1.0f, 0f, false),
    )
    "B031" -> listOf(
        VeilStroke("M15 4l6 5.5-6 5.5M20.4 9.5H9a6 6 0 0 0-6 6v4.4", false, true, 1.0f, 0f, false),
    )
    "B032" -> listOf(
        VeilStroke("M3 7.4h17.6l-4.4-4.3M21 16.6H3.4l4.4 4.3", false, true, 1.0f, 0f, false),
    )
    "B033" -> listOf(
        VeilStroke("M6.8 21V3l-4.4 4.5M17.2 3v18l4.4-4.5", false, true, 1.0f, 0f, false),
    )
    "B034" -> listOf(
        VeilStroke("M14 3h7v7m0-7-7 7M3 14v7h7m-7 0 7-7", false, true, 1.0f, 0f, false),
    )
    "B035" -> listOf(
        VeilStroke("M21 10h-7V3m0 7 7-7M3 14h7v7m0-7-7 7", false, true, 1.0f, 0f, false),
    )
    "B036" -> listOf(
        VeilStroke("M3 9V5q0-2 2-2h4m6 0h4q2 0 2 2v4m0 6v4q0 2-2 2h-4m-6 0H5q-2 0-2-2v-4", false, true, 1.0f, 0f, false),
    )
    "B037" -> listOf(
        VeilStroke("M4 12h16M12 4v16", false, true, 1.0f, 0f, false),
    )
    "B038" -> listOf(
        VeilStroke("M4 12h16", false, true, 1.0f, 0f, false),
    )
    "B039" -> listOf(
        VeilStroke("M5.5 5.5l13 13m0-13-13 13", false, true, 1.0f, 0f, false),
    )
    "B040" -> listOf(
        VeilStroke("M3.7 12.2 9 17.5 20.4 6.3", false, true, 1.0f, 0f, false),
    )
    "B041" -> listOf(
        VeilStroke("M2.85 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M10.35 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M17.85 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", true, false, 1.0f, 0f, false),
    )
    "B042" -> listOf(
        VeilStroke("M10.35 4.5a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M10.35 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M10.35 19.5a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", true, false, 1.0f, 0f, false),
    )
    "B043" -> listOf(
        VeilStroke("M14 5.1l1.8-1.8A3.45 3.45 0 1 1 20.7 8.2L9.4 19.5 2.6 21.4 4.5 14.6ZM13.8 5.3l4.9 4.9", false, true, 1.0f, 0f, false),
    )
    "B044" -> listOf(
        VeilStroke("M11.5 3H7C4 3 3 4 3 7v10q0 4 4 4h10q4 0 4-4v-4.5M9.5 14.5l3.7-1L21 5.7 18.3 3l-7.8 7.8Z", false, true, 1.0f, 0f, false),
    )
    "B045" -> listOf(
        VeilStroke("M11.1 7.8H17.7Q21.0 7.8 21.0 11.1V17.7Q21.0 21.0 17.7 21.0H11.1Q7.8 21.0 7.8 17.7V11.1Q7.8 7.8 11.1 7.8Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3 15V6.3Q3 3 6.3 3H15", false, true, 1.0f, 0f, false),
    )
    "B046" -> listOf(
        VeilStroke("M3.3 6.2h17.4M5.4 6.5l1 12Q6.6 21 9 21h6q2.4 0 2.6-2.5l1-12M9 6V4.2q0-1.7 1.7-1.7h2.6Q15 2.5 15 4.2V6M10 10.7v5.7m4-5.7v5.7", false, true, 1.0f, 0f, false),
    )
    "B047" -> listOf(
        VeilStroke("M3.7 3.6h16.6q1.6 0 1 1.6l-7.1 8.4v5.1L10 21v-7.4L2.7 5.2q-.6-1.6 1-1.6Z", false, true, 1.0f, 0f, false),
    )
    "B048" -> listOf(
        VeilStroke("M5.8 7.1a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12.8 16.9a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.5 7.1h3.2m5.6 0h10.2M2.5 16.9h10.2m5.6 0h3.2", false, true, 1.0f, 0f, false),
    )
    "B049" -> listOf(
        VeilStroke("M14.6 9.4 9.4 14.6M11 6.2l1.9-2a4.9 4.9 0 0 1 6.9 6.9L17.9 13M13 17.8l-1.9 2a4.9 4.9 0 0 1-6.9-6.9L6.1 11", false, true, 1.0f, 0f, false),
    )
    "B050" -> listOf(
        VeilStroke("M8.0 9.6H16.0Q19.6 9.6 19.6 13.2V17.699999999999996Q19.6 21.299999999999997 16.0 21.299999999999997H8.0Q4.4 21.299999999999997 4.4 17.699999999999996V13.2Q4.4 9.6 8.0 9.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.5 9.5V7.2a4.5 4.5 0 0 1 9 0v2.3M12 14v3", false, true, 1.0f, 0f, false),
    )
    "B051" -> listOf(
        VeilStroke("M8.0 9.6H16.0Q19.6 9.6 19.6 13.2V17.699999999999996Q19.6 21.299999999999997 16.0 21.299999999999997H8.0Q4.4 21.299999999999997 4.4 17.699999999999996V13.2Q4.4 9.6 8.0 9.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.5 9.5V7.2a4.5 4.5 0 0 1 8.9-1M12 14v3", false, true, 1.0f, 0f, false),
    )
    "B052" -> listOf(
        VeilStroke("M8.75 12.0a3.25 3.25 0 1 0 6.5 0a3.25 3.25 0 1 0 -6.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.2 12Q6 5.2 12 5.2T21.8 12Q18 18.8 12 18.8T2.2 12Z", false, true, 1.0f, 0f, false),
    )
    "B053" -> listOf(
        VeilStroke("M3 3l18 18M6 6.7Q3.8 8.5 2.3 12q3.2 6.8 9.7 6.8 2.3 0 4.2-.9M10 5.4q6.6-1.7 11.7 6.6-.8 2-2.6 3.8M9.4 9.6a3.4 3.4 0 0 0 5 5", false, true, 1.0f, 0f, false),
    )
    "B054" -> listOf(
        VeilStroke("M8.0 3.0H16.0Q21.0 3.0 21.0 8.0V16.0Q21.0 21.0 16.0 21.0H8.0Q3.0 21.0 3.0 16.0V8.0Q3.0 3.0 8.0 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.5 11.9l3 3.1 6.3-6.4", false, true, 1.0f, 0f, false),
    )
    "B055" -> listOf(
        VeilStroke("M2.5 8V6.6q0-3 3.1-3h3.1c2.3 0 2.4 2.8 4.8 2.8h4.9q3.1 0 3.1 3.1v7.8q0 3.1-3.1 3.1H5.6q-3.1 0-3.1-3.1V8Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.8 10h18.5", false, true, 1.0f, 0f, false),
    )
    "B056" -> listOf(
        VeilStroke("M2.5 8V6.6q0-3 3.1-3h3.1c2.3 0 2.4 2.8 4.8 2.8h4.9q3.1 0 3.1 3.1v7.8q0 3.1-3.1 3.1H5.6q-3.1 0-3.1-3.1V8Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 10.2v6.4M8.8 13.4h6.4", false, true, 1.0f, 0f, false),
    )
    "B057" -> listOf(
        VeilStroke("M6.8 2.5h6.9l5.8 5.8v10q0 3.2-3.2 3.2H7.7q-3.2 0-3.2-3.2V5.7q0-3.2 2.3-3.2ZM13 2.6v4q0 2.4 2.4 2.4h4", false, true, 1.0f, 0f, false),
    )
    "B058" -> listOf(
        VeilStroke("M6.8 2.5h6.9l5.8 5.8v10q0 3.2-3.2 3.2H7.7q-3.2 0-3.2-3.2V5.7q0-3.2 2.3-3.2ZM13 2.6v4q0 2.4 2.4 2.4h4", false, true, 1.0f, 0f, false),
        VeilStroke("M8.6 12.8h6.8m-6.8 4h4.5", false, true, 1.0f, 0f, false),
    )
    "B059" -> listOf(
        VeilStroke("M7.300000000000001 2.5H16.599999999999998Q19.7 2.5 19.7 5.6V18.4Q19.7 21.5 16.599999999999998 21.5H7.300000000000001Q4.2 21.5 4.2 18.4V5.6Q4.2 2.5 7.300000000000001 2.5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.3 3v14m-4 2.6c.4-2.1 1.9-2.7 4.2-2.7h11", false, true, 1.0f, 0f, false),
    )
    "B060" -> listOf(
        VeilStroke("M4.300000000000001 3.0H19.7Q21.3 3.0 21.3 4.6V6.4Q21.3 8.0 19.7 8.0H4.300000000000001Q2.7 8.0 2.7 6.4V4.6Q2.7 3.0 4.300000000000001 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4.3 8v9.7q0 3 3 3h9.4q3 0 3-3V8M9 12.5h6", false, true, 1.0f, 0f, false),
    )
    "B061" -> listOf(
        VeilStroke("M18.6 10.4l-8.2 8.2A4.8 4.8 0 0 1 3.6 12L13 2.8a3.5 3.5 0 0 1 5 5L8 17.7a2 2 0 0 1-2.8-2.8L14 6.2", false, true, 1.0f, 0f, false),
    )
    "B062" -> listOf(
        VeilStroke("M10.5 2.4H13.5Q15.5 2.4 15.5 4.4V5.4Q15.5 7.4 13.5 7.4H10.5Q8.5 7.4 8.5 5.4V4.4Q8.5 2.4 10.5 2.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.5 5H7q-3 0-3 3v10.5q0 3 3 3h10q3 0 3-3V8q0-3-3-3h-1.5M8.3 12H16m-7.7 4.5h4.4", false, true, 1.0f, 0f, false),
    )
    "B063" -> listOf(
        VeilStroke("M7 19a5 5 0 0 1-.8-9.9A6.7 6.7 0 0 1 19 10a4.6 4.6 0 0 1-1.3 9Z", false, true, 1.0f, 0f, false),
    )
    "B064" -> listOf(
        VeilStroke("M12 2.5v12.3m-5.4-5 5.4 5.4 5.4-5.4M3 15v2.8q0 3 3 3h12q3 0 3-3V15", false, true, 1.0f, 0f, false),
    )
    "B065" -> listOf(
        VeilStroke("M12 15V2.8L6.7 8m5.3-5.2L17.3 8M3 15v2.8q0 3 3 3h12q3 0 3-3V15", false, true, 1.0f, 0f, false),
    )
    "B066" -> listOf(
        VeilStroke("M12 13.5V2.4L7.6 6.8M12 2.4l4.4 4.4M7 9H6q-2.2 0-2.2 2.2v7.6Q3.8 21 6 21h12q2.2 0 2.2-2.2v-7.6Q20.2 9 18 9h-1", false, true, 1.0f, 0f, false),
    )
    "B067" -> listOf(
        VeilStroke("M10 3H6.3Q3 3 3 6.3v11.4Q3 21 6.3 21h11.4q3.3 0 3.3-3.3V14M12 12l9-9m-6.2 0H21v6.2", false, true, 1.0f, 0f, false),
    )
    "B068" -> listOf(
        VeilStroke("M6 3h10l5 5v10q0 3-3 3H6q-3 0-3-3V6q0-3 3-3ZM8 3v5h7V3M8 21v-7h8v7", false, true, 1.0f, 0f, false),
    )
    "B069" -> listOf(
        VeilStroke("M3.2 7.2 12 2.4l8.8 4.8v9.6L12 21.6l-8.8-4.8ZM3.3 7.3l8.7 4.9 8.7-4.9M12 12.3v9M7.4 5l9 4.7", false, true, 1.0f, 0f, false),
    )
    "B070" -> listOf(
        VeilStroke("M4 6.1a8 3.6 0 1 0 16 0 8 3.6 0 1 0-16 0ZM4 6v12c0 4.7 16 4.7 16 0V6M4 12c0 4.7 16 4.7 16 0", false, true, 1.0f, 0f, false),
    )
    "B071" -> listOf(
        VeilStroke("M8.3 14.0H15.7Q17.0 14.0 17.0 15.3V20.2Q17.0 21.5 15.7 21.5H8.3Q7.0 21.5 7.0 20.2V15.3Q7.0 14.0 8.3 14.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7 7.4v-5h10v5m0 10.3h2q2.5 0 2.5-2.5v-5.1q0-2.6-2.6-2.6H5.1q-2.6 0-2.6 2.6v5.1q0 2.5 2.5 2.5h2M17.1 11h.8", false, true, 1.0f, 0f, false),
    )
    "B072" -> listOf(
        VeilStroke("M3 5.2Q3 3 5.2 3h6.4q1 0 1.8.8l7 7q1.7 1.7 0 3.4l-6.2 6.2q-1.7 1.7-3.4 0l-7-7Q3 12.6 3 11.6ZM9.3 8A1.3 1.3 0 1 1 6.7 8a1.3 1.3 0 1 1 2.6 0Z", false, true, 1.0f, 0f, false),
    )
    "B073" -> listOf(
        VeilStroke("M7.65 7.7a4.35 4.35 0 1 0 8.7 0a4.35 4.35 0 1 0 -8.7 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3.9 20.8c0-4.1 3.45-6.3 8.1-6.3s8.1 2.2 8.1 6.3", false, true, 1.0f, 0f, false),
    )
    "B074" -> listOf(
        VeilStroke("M5.1 8.0a3.9 3.9 0 1 0 7.8 0a3.9 3.9 0 1 0 -7.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.4 20.2c0-7.2 13.2-7.2 13.2 0M15.5 4.6a3.6 3.6 0 0 1 0 6.9M17.5 14.5q4.1.9 4.1 5.2", false, true, 1.0f, 0f, false),
    )
    "B075" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.8 10.0a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0 -6.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.8 18.4c1.4-4.7 11-4.7 12.4 0", false, true, 1.0f, 0f, false),
    )
    "B076" -> listOf(
        VeilStroke("M5.1 8.0a4.1 4.1 0 1 0 8.2 0a4.1 4.1 0 1 0 -8.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.5 20.5c0-7.8 13.4-7.8 13.4 0M18.7 6.9v6.2m-3.1-3.1h6.2", false, true, 1.0f, 0f, false),
    )
    "B077" -> listOf(
        VeilStroke("M6.2 18.5Q3 16.6 2.6 12.8C2 6.8 5.8 3.1 12 3.1c5.6 0 9.5 3 9.5 8.4s-4 8.5-9.5 8.5l-1.7-.1-4.8 1.8.7-3.2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.8 10h8.4m-8.4 3.9h5.1", false, true, 1.0f, 0f, false),
    )
    "B078" -> listOf(
        VeilStroke("M6.5 4.3H17.5Q21.5 4.3 21.5 8.3V15.7Q21.5 19.7 17.5 19.7H6.5Q2.5 19.7 2.5 15.7V8.3Q2.5 4.3 6.5 4.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3.8 6.2l6.3 5.5q1.9 1.7 3.8 0l6.3-5.5", false, true, 1.0f, 0f, false),
    )
    "B079" -> listOf(
        VeilStroke("M3.1 9.7 20 2.8q1.7-.7 1.1 1.2l-6.7 16.6q-.6 1.5-1.6 0l-2.9-6.4L3 11.3q-1.4-.7.1-1.6ZM10 14l6.1-6.2", false, true, 1.0f, 0f, false),
    )
    "B080" -> listOf(
        VeilStroke("M5.4 3.2q2.2-1.3 3.3.8l1.4 3.4q.6 1.5-.7 2.4l-1.2 1a13 13 0 0 0 5 5l1-1.2q.9-1.3 2.4-.7l3.4 1.4q2.1 1.1.8 3.3l-1 1.5c-2.9 4.3-12.7-2.9-16-9.6q-2.8-5.1.2-6.6Z", false, true, 1.0f, 0f, false),
    )
    "B081" -> listOf(
        VeilStroke("M5.4 9.4a6.6 6.6 0 1 1 13.2 0v2.3q0 2 1.6 4.3.8 1.8-1.5 1.8H5.3Q3 17.8 3.8 16q1.6-2.3 1.6-4.3ZM9.7 20.7q2.3 1.8 4.6 0", false, true, 1.0f, 0f, false),
    )
    "B082" -> listOf(
        VeilStroke("M12 20.6C9.5 19.1 2.6 14.4 2.6 8.9 2.6 3.4 9 1.5 12 6 15 1.5 21.4 3.4 21.4 8.9c0 5.5-6.9 10.2-9.4 11.7Z", false, true, 1.0f, 0f, false),
    )
    "B083" -> listOf(
        VeilStroke("M11.1 3q.9-1.6 1.8 0l2.7 5.1 5.2.9q1.9.3.6 1.6L17.5 15l.7 5.1q.3 1.9-1.4 1L12 18.7l-4.8 2.4q-1.7.9-1.4-1l.7-5.1-3.9-4.4q-1.3-1.3.6-1.6l5.2-.9Z", false, true, 1.0f, 0f, false),
    )
    "B084" -> listOf(
        VeilStroke("M5.2 6.4Q5.2 3 8.6 3h6.8q3.4 0 3.4 3.4v13.5q0 2-1.7.9L12 17.5l-5.1 3.3q-1.7 1.1-1.7-.9Z", false, true, 1.0f, 0f, false),
    )
    "B085" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.9 10.0a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M13.9 10.0a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M8.6 14.4q3.4 4.7 6.8 0", false, true, 1.0f, 0f, false),
    )
    "B086" -> listOf(
        VeilStroke("M4.7 21.4V4.6C10 .3 14.4 8 20 3.8v10.5c-5.6 4.2-10-3.5-15.3.8", false, true, 1.0f, 0f, false),
    )
    "B087" -> listOf(
        VeilStroke("M8.0 12.0a4.0 4.0 0 1 0 8.0 0a4.0 4.0 0 1 0 -8.0 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16 9v5c0 3.4 5.4 2.9 5.4-2a9.4 9.4 0 1 0-4.6 8.1", false, true, 1.0f, 0f, false),
    )
    "B088" -> listOf(
        VeilStroke("M2.5 12.0a3.0 3.0 0 1 0 6.0 0a3.0 3.0 0 1 0 -6.0 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.8 5.0a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.8 19.0a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.1 10.5l7.9-4M8.1 13.5l7.9 4", false, true, 1.0f, 0f, false),
    )
    "B089" -> listOf(
        VeilStroke("M7.2 10.1 11 4q.6-2.3 2.2-1.7 2 .7 1.4 4.4l-.3 2.1h4.3q3.5 0 2.7 3.5l-1.5 6.2q-.5 2.1-3 2.1h-12q-1.9 0-1.9-1.9v-6.6q0-2 1.9-2ZM7.2 10v10.3", false, true, 1.0f, 0f, false),
    )
    "B090" -> listOf(
        VeilStroke("M5.5 8.9a6.5 6.5 0 1 0 13.0 0a6.5 6.5 0 1 0 -13.0 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.3 13.6l-1.5 7.9 6.2-2.8 6.2 2.8-1.5-7.9M9.1 9l1.9 1.8L14.6 7", false, true, 1.0f, 0f, false),
    )
    "B091" -> listOf(
        VeilStroke("M8.0 3.0H16.0Q21.0 3.0 21.0 8.0V16.0Q21.0 21.0 16.0 21.0H8.0Q3.0 21.0 3.0 16.0V8.0Q3.0 3.0 8.0 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6.799999999999999 8.8a1.9 1.9 0 1 0 3.8 0a1.9 1.9 0 1 0 -3.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4 18.8l4-4a2 2 0 0 1 2.8 0l1.7 1.7 3.8-4.2q1.2-1.3 2.5-.1L21 14.4", false, true, 1.0f, 0f, false),
    )
    "B092" -> listOf(
        VeilStroke("M7.95 12.9a4.05 4.05 0 1 0 8.1 0a4.05 4.05 0 1 0 -8.1 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.5 9Q2.5 6 5.5 6H7l1.5-2.5h7L17 6h1.5q3 0 3 3v8.4q0 3-3 3h-13q-3 0-3-3Z", false, true, 1.0f, 0f, false),
    )
    "B093" -> listOf(
        VeilStroke("M5.9 5.0H12.4Q15.9 5.0 15.9 8.5V15.5Q15.9 19.0 12.4 19.0H5.9Q2.4 19.0 2.4 15.5V8.5Q2.4 5.0 5.9 5.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16 10l4.2-2.7q1.4-1 1.4.7v8q0 1.7-1.4.7L16 14Z", false, true, 1.0f, 0f, false),
    )
    "B094" -> listOf(
        VeilStroke("M2.6999999999999997 17.7a3.1 3.1 0 1 0 6.2 0a3.1 3.1 0 1 0 -6.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14.200000000000001 15.7a3.1 3.1 0 1 0 6.2 0a3.1 3.1 0 1 0 -6.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.9 17.7V5.4l11.5-2.5v12.8M9 9.5 20 7", false, true, 1.0f, 0f, false),
    )
    "B095" -> listOf(
        VeilStroke("M12.0 2.3H12.0Q15.799999999999999 2.3 15.799999999999999 6.1V11.099999999999998Q15.799999999999999 14.899999999999999 12.0 14.899999999999999H12.0Q8.2 14.899999999999999 8.2 11.099999999999998V6.1Q8.2 2.3 12.0 2.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4.5 10.7a7.5 7.5 0 0 0 15 0M12 18.2v3.5", false, true, 1.0f, 0f, false),
    )
    "B096" -> listOf(
        VeilStroke("M3 9.5q0-1.1 1.2-1.1h3.2L12 4q1.1-.8 1.1.6v14.8q0 1.4-1.1.6l-4.6-4.4H4.2Q3 15.6 3 14.5ZM16.4 8.7a5.7 5.7 0 0 1 0 6.6m2.7-9.4a9.8 9.8 0 0 1 0 12.2", false, true, 1.0f, 0f, false),
    )
    "B097" -> listOf(
        VeilStroke("M3 9.5q0-1.1 1.2-1.1h3.2L12 4q1.1-.8 1.1.6v14.8q0 1.4-1.1.6l-4.6-4.4H4.2Q3 15.6 3 14.5ZM17 9.7l4.4 4.6m0-4.6L17 14.3", false, true, 1.0f, 0f, false),
    )
    "B098" -> listOf(
        VeilStroke("M6 5.1q0-2.7 2.5-1.4l11.4 6.8q2.1 1.5 0 3L8.5 20.3Q6 21.6 6 18.9Z", false, true, 1.0f, 0f, false),
    )
    "B099" -> listOf(
        VeilStroke("M6.6 4.0H8.0Q9.6 4.0 9.6 5.6V18.4Q9.6 20.0 8.0 20.0H6.6Q5.0 20.0 5.0 18.4V5.6Q5.0 4.0 6.6 4.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.0 4.0H17.4Q19.0 4.0 19.0 5.6V18.4Q19.0 20.0 17.4 20.0H16.0Q14.4 20.0 14.4 18.4V5.6Q14.4 4.0 16.0 4.0Z", false, true, 1.0f, 0f, false),
    )
    "B100" -> listOf(
        VeilStroke("M4.5 6q0-2.5 2.3-1L16 11a1.2 1.2 0 0 1 0 2l-9.2 6q-2.3 1.5-2.3-1ZM19.5 4.7v14.6", false, true, 1.0f, 0f, false),
    )
    "B101" -> listOf(
        VeilStroke("M4.5 6q0-2.5 2.3-1L16 11a1.2 1.2 0 0 1 0 2l-9.2 6q-2.3 1.5-2.3-1ZM19.5 4.7v14.6", false, true, 1.0f, 180f, false),
    )
    "B102" -> listOf(
        VeilStroke("M5.300000000000001 12.0H6.2Q8.4 12.0 8.4 14.2V18.3Q8.4 20.5 6.2 20.5H5.300000000000001Q3.1 20.5 3.1 18.3V14.2Q3.1 12.0 5.300000000000001 12.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M17.8 12.0H18.7Q20.9 12.0 20.9 14.2V18.3Q20.9 20.5 18.7 20.5H17.8Q15.6 20.5 15.6 18.3V14.2Q15.6 12.0 17.8 12.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3.1 15v-3.1a8.9 8.9 0 1 1 17.8 0V15", false, true, 1.0f, 0f, false),
    )
    "B103" -> listOf(
        VeilStroke("M3 9.7v4.6M7.5 6v12M12 2.5v19M16.5 7v10M21 9.7v4.6", false, true, 1.0f, 0f, false),
    )
    "B104" -> listOf(
        VeilStroke("M6.8 2.5V15q0 2.2 2.2 2.2h12.5M2.5 6.8H15q2.2 0 2.2 2.2v12.5", false, true, 1.0f, 0f, false),
    )
    "B105" -> listOf(
        VeilStroke("M9.55 12.7a1.75 1.75 0 1 0 3.5 0a1.75 1.75 0 1 0 -3.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3 21l2-12 9-4 5 5-4 9ZM3 21l7-7M14 5l2.1-2.1q.9-.9 1.8 0l3.2 3.2q.9.9 0 1.8L19 10", false, true, 1.0f, 0f, false),
    )
    "B106" -> listOf(
        VeilStroke("M5.95 10.0a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M9.55 6.9a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M14.35 8.1a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M10.8 21.2A9.3 9.3 0 1 1 21.3 12c0 3-2.2 3.7-4.9 3.2-3.9-.8-.4 6.9-5.6 6Z", false, true, 1.0f, 0f, false),
    )
    "B107" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 3v18M15.3 7.9v8.2m2.8-5.2v2.2", false, true, 1.0f, 0f, false),
    )
    "B108" -> listOf(
        VeilStroke("M3.1 8.1V4h17.8v4.1M12 4.4v15.5M7.8 20h8.4", false, true, 1.0f, 0f, false),
    )
    "B109" -> listOf(
        VeilStroke("M5.5 3.4H18.5Q21.7 3.4 21.7 6.6V13.7Q21.7 16.9 18.5 16.9H5.5Q2.3 16.9 2.3 13.7V6.6Q2.3 3.4 5.5 3.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 17v3.8M7.8 21h8.4", false, true, 1.0f, 0f, false),
    )
    "B110" -> listOf(
        VeilStroke("M7.6 2.2H16.4Q20.0 2.2 20.0 5.800000000000001V18.2Q20.0 21.8 16.4 21.8H7.6Q4.0 21.8 4.0 18.2V5.800000000000001Q4.0 2.2 7.6 2.2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10 18.5h4", false, true, 1.0f, 0f, false),
    )
    "B111" -> listOf(
        VeilStroke("M9.2 2.1H14.8Q18.0 2.1 18.0 5.300000000000001V18.700000000000003Q18.0 21.900000000000002 14.8 21.900000000000002H9.2Q6.0 21.900000000000002 6.0 18.700000000000003V5.300000000000001Q6.0 2.1 9.2 2.1Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.5 5h3m-3.1 13.8h3.2", false, true, 1.0f, 0f, false),
    )
    "B112" -> listOf(
        VeilStroke("M9.2 5.5H14.8Q19.0 5.5 19.0 9.7V14.3Q19.0 18.5 14.8 18.5H9.2Q5.0 18.5 5.0 14.3V9.7Q5.0 5.5 9.2 5.5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8 5.7l.7-3.2h6.6l.7 3.2M8 18.3l.7 3.2h6.6l.7-3.2", false, true, 1.0f, 0f, false),
    )
    "B113" -> listOf(
        VeilStroke("M5.3 5.1H18.7Q21.7 5.1 21.7 8.1V15.899999999999999Q21.7 18.9 18.7 18.9H5.3Q2.3 18.9 2.3 15.899999999999999V8.1Q2.3 5.1 5.3 5.1Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.12 9.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M5.12 12.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M8.12 9.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M8.12 12.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M11.12 9.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M11.12 12.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M14.12 9.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M14.12 12.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M17.12 9.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M17.12 12.0a0.88 0.88 0 1 0 1.76 0a0.88 0.88 0 1 0 -1.76 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M8.3 15.2h7.4", false, true, 1.0f, 0f, false),
    )
    "B114" -> listOf(
        VeilStroke("M10.55 18.7a1.45 1.45 0 1 0 2.9 0a1.45 1.45 0 1 0 -2.9 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M2 8a15 15 0 0 1 20 0M5.2 11.4a10.4 10.4 0 0 1 13.6 0M8.5 14.9a5.6 5.6 0 0 1 7 0", false, true, 1.0f, 0f, false),
    )
    "B115" -> listOf(
        VeilStroke("M5 6.1 17.3 16.8 11.5 21.4V2.6l5.8 4.6L5 17.9", false, true, 1.0f, 0f, false),
    )
    "B116" -> listOf(
        VeilStroke("M4.7 6.4H16.900000000000002Q19.6 6.4 19.6 9.100000000000001V14.900000000000002Q19.6 17.6 16.900000000000002 17.6H4.7Q2.0 17.6 2.0 14.900000000000002V9.100000000000001Q2.0 6.4 4.7 6.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M22 10v4M5.8 10v4M9.5 10v4m3.7-4v4", false, true, 1.0f, 0f, false),
    )
    "B117" -> listOf(
        VeilStroke("M13.6 2.3 4.5 13Q3.4 14.2 5 14.2h5.5l-.9 7.4 9.9-11q1.1-1.2-.7-1.2h-6.2Z", false, true, 1.0f, 0f, false),
    )
    "B118" -> listOf(
        VeilStroke("M7.55 12.0a4.45 4.45 0 1 0 8.9 0a4.45 4.45 0 1 0 -8.9 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 2v2.2m0 15.6V22M2 12h2.2m15.6 0H22M4.9 4.9l1.55 1.55m11.1 11.1 1.55 1.55M4.9 19.1l1.55-1.55m11.1-11.1 1.55-1.55", false, true, 1.0f, 0f, false),
    )
    "B119" -> listOf(
        VeilStroke("M20.6 14.9A9.2 9.2 0 0 1 9.1 3.4 9.2 9.2 0 1 0 20.6 14.9Z", false, true, 1.0f, 0f, false),
    )
    "B120" -> listOf(
        VeilStroke("M8.7 12.0a3.3 3.3 0 1 0 6.6 0a3.3 3.3 0 1 0 -6.6 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.9 2.7q1.1-.6 2.2 0l6.2 3.6q1.1.6 1.1 1.9v7.6q0 1.3-1.1 1.9l-6.2 3.6q-1.1.6-2.2 0l-6.2-3.6q-1.1-.6-1.1-1.9V8.2q0-1.3 1.1-1.9Z", false, true, 1.0f, 0f, false),
    )
    "B121" -> listOf(
        VeilStroke("M12 2.5 20 5v6.4q-.2 6.7-8 10.2-7.8-3.5-8-10.2V5ZM8.7 11.9l2.2 2.2 4.6-4.7", false, true, 1.0f, 0f, false),
    )
    "B122" -> listOf(
        VeilStroke("M4 12a8 8 0 1 1 16 0v3M4 16v1m3.5 2q1-3 1-7a3.5 3.5 0 0 1 7 0q0 3.7 1.4 7.5M12 12q0 5.5-1.1 9", false, true, 1.0f, 0f, false),
    )
    "B123" -> listOf(
        VeilStroke("M3 8V6q0-3 3-3h2m8 0h2q3 0 3 3v2m0 8v2q0 3-3 3h-2m-8 0H6q-3 0-3-3v-2M3 12h18", false, true, 1.0f, 0f, false),
    )
    "B124" -> listOf(
        VeilStroke("M7 7l-5 5 5 5m10-10 5 5-5 5M14 3l-4 18", false, true, 1.0f, 0f, false),
    )
    "B125" -> listOf(
        VeilStroke("M12 2.3v8.2M7 5.2a8.8 8.8 0 1 0 10 0", false, true, 1.0f, 0f, false),
    )
    "B126" -> listOf(
        VeilStroke("M10.5 5.1c.7 5.6 2.4 7.3 8 8-5.6.7-7.3 2.4-8 8-.7-5.6-2.4-7.3-8-8 5.6-.7 7.3-2.4 8-8ZM18.5 2v6M15.5 5h6", false, true, 1.0f, 0f, false),
    )
    "B127" -> listOf(
        VeilStroke("M7.0 4.7H17.0Q21.0 4.7 21.0 8.7V17.4Q21.0 21.4 17.0 21.4H7.0Q3.0 21.4 3.0 17.4V8.7Q3.0 4.7 7.0 4.7Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.2 14.9a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0 -2.4 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M12.100000000000001 14.9a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0 -2.4 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M3.2 10h17.6M8 2.3v4.8m8-4.8v4.8", false, true, 1.0f, 0f, false),
    )
    "B128" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 6.4v6l3.8 2.2", false, true, 1.0f, 0f, false),
    )
    "B129" -> listOf(
        VeilStroke("M4.0 13.4a8.0 8.0 0 1 0 16.0 0a8.0 8.0 0 1 0 -16.0 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9.5 2h5M18 7.8l2.3-2.3M12 13.5l2.3-4.1", false, true, 1.0f, 0f, false),
    )
    "B130" -> listOf(
        VeilStroke("M3 4v5h5M3.5 9a9 9 0 1 1 .2 6.3M12 7v5.5l3.4 2", false, true, 1.0f, 0f, false),
    )
    "B131" -> listOf(
        VeilStroke("M4.8 10.0H5.2Q7.0 10.0 7.0 11.8V19.2Q7.0 21.0 5.2 21.0H4.8Q3.0 21.0 3.0 19.2V11.8Q3.0 10.0 4.8 10.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M11.8 3.0H12.2Q14.0 3.0 14.0 4.8V19.2Q14.0 21.0 12.2 21.0H11.8Q10.0 21.0 10.0 19.2V4.8Q10.0 3.0 11.8 3.0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M18.8 7.0H19.2Q21.0 7.0 21.0 8.8V19.2Q21.0 21.0 19.2 21.0H18.8Q17.0 21.0 17.0 19.2V8.8Q17.0 7.0 18.8 7.0Z", false, true, 1.0f, 0f, false),
    )
    "B132" -> listOf(
        VeilStroke("M2.5 17.8l6.3-6.7 4.6 4.4L21.5 6M15.4 6h6.1v6.1", false, true, 1.0f, 0f, false),
    )
    "B133" -> listOf(
        VeilStroke("M10 3.1a9.2 9.2 0 1 0 10.9 10.8H10ZM13.5 2.4a9.5 9.5 0 0 1 8.1 8.1h-8.1Z", false, true, 1.0f, 0f, false),
    )
    "B134" -> listOf(
        VeilStroke("M2 12h4.2L9.7 3 14 21l3.7-9H22", false, true, 1.0f, 0f, false),
    )
    "B135" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6.6 12.0a5.4 5.4 0 1 0 10.8 0a5.4 5.4 0 1 0 -10.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.35 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", true, false, 1.0f, 0f, false),
    )
    "B136" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8 12h8m-4-4v8", false, true, 1.0f, 0f, false),
    )
    "B137" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.6 12.2l3.1 3.1 5.9-6.1", false, true, 1.0f, 0f, false),
    )
    "B138" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.9 8.9l6.2 6.2m0-6.2-6.2 6.2", false, true, 1.0f, 0f, false),
    )
    "B139" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.94 7.9a1.06 1.06 0 1 0 2.12 0a1.06 1.06 0 1 0 -2.12 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M12 11.4v5.1", false, true, 1.0f, 0f, false),
    )
    "B140" -> listOf(
        VeilStroke("M10.95 16.4a1.05 1.05 0 1 0 2.1 0a1.05 1.05 0 1 0 -2.1 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M10.2 4.5q1.8-3.1 3.6 0l7.5 13q1.7 3-1.7 3H4.4q-3.4 0-1.7-3ZM12 9v4", false, true, 1.0f, 0f, false),
    )
    "B141" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.96 16.8a1.04 1.04 0 1 0 2.08 0a1.04 1.04 0 1 0 -2.08 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M9 9.3c.1-1.8 1.3-2.8 3.1-2.8 1.7 0 3 1 3 2.7 0 2.5-3.1 2.4-3.1 4.2", false, true, 1.0f, 0f, false),
    )
    "B142" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.3 8.8H13.700000000000001Q15.200000000000001 8.8 15.200000000000001 10.3V13.700000000000001Q15.200000000000001 15.200000000000001 13.700000000000001 15.200000000000001H10.3Q8.8 15.200000000000001 8.8 13.700000000000001V10.3Q8.8 8.8 10.3 8.8Z", false, true, 1.0f, 0f, false),
    )
    "B143" -> listOf(
        VeilStroke("M2.75 12.0a9.25 9.25 0 1 0 18.5 0a9.25 9.25 0 1 0 -18.5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.5 5.5l13 13", false, true, 1.0f, 0f, false),
    )
    "B144" -> listOf(
        VeilStroke("M12.318 2.906A9.1 9.1 0 1 1 3.21 9.645", false, true, 1.0f, 0f, false),
    )
    "B145" -> listOf(
        VeilStroke("M3 9V5a2 2 0 0 1 2-2h4m6 0h4a2 2 0 0 1 2 2v4m0 6v4q0 2-2 2h-4m-6 0H5q-2 0-2-2v-4M7 9.3 12 6.5l5 2.8v5.5l-5 2.7-5-2.7ZM7 9.3l5 2.8 5-2.8m-5 2.8v5.2", false, true, 1.0f, 0f, false),
    )
    "B146" -> listOf(
        VeilStroke("M12 2v20M2 12h20M9 5l3-3 3 3m-6 14 3 3 3-3M5 9l-3 3 3 3m14 0 3-3-3-3", false, true, 1.0f, 0f, false),
    )
    "B147" -> listOf(
        VeilStroke("M4 9a8.6 8.6 0 1 0 2-3M3.5 3.5V9H9M12 10v4m-2-2h4", false, true, 1.0f, 0f, false),
    )
    "B148" -> listOf(
        VeilStroke("M15 4h5v5m0-5-9.5 9.5M4 12V6q0-2 2-2h4m10 10v4q0 2-2 2H4v-5h5v5", false, true, 1.0f, 0f, false),
    )
    "B149" -> listOf(
        VeilStroke("M12 13V3m-3 3 3-3 3 3m-3 7 8.2 5M16 19l4.6-.7-.6-4.5M12 13l-8.2 5M8 19l-4.6-.7.6-4.5", false, true, 1.0f, 0f, false),
    )
    "B150" -> listOf(
        VeilStroke("M2 7.5h20M2 16.5h20M7.5 2v20M16.5 2v20", false, true, 1.0f, 0f, false),
    )
    "B151" -> listOf(
        VeilStroke("M9 3h6v5H9zM3 16h6v5H3zM15 16h6v5h-6zM12 8v4m-6 4v-4h12v4", false, true, 1.0f, 0f, false),
    )
    "B152" -> listOf(
        VeilStroke("M3.2 7.2 12 2.4l8.8 4.8v9.6L12 21.6l-8.8-4.8ZM3.2 7.2 12 12l8.8-4.8M12 12v9M12 2.5v4.7L7.5 9.5v4.9l4.5 2.5 4.5-2.5V9.5L12 7.2", false, true, 1.0f, 0f, false),
    )
    "B153" -> listOf(
        VeilStroke("M21.5 12A9.5 9.5 0 1 1 2.5 12a9.5 9.5 0 1 1 19 0ZM6.3 10a6 6 0 0 1 5-4m9.3 2.3c-1 10.8-12 10.3-16 9.2", false, true, 1.0f, 0f, false),
    )
    "B154" -> listOf(
        VeilStroke("M3 17.6 14.6 6l3.5 3.5L6.5 21H3ZM11 9.6l3.5 3.5M6.8 3v5m-2.5-2.5h5M19 14v6m-3-3h6M20 2v4m-2-2h4", false, true, 1.0f, 0f, false),
    )
    "B155" -> listOf(
        VeilStroke("M9 17h6c0-3.7 4-4.3 4-8A7 7 0 0 0 5 9c0 3.7 4 4.3 4 8ZM9.8 21h4.4M12 17v-6l2-2m-4 0 2 2", false, true, 1.0f, 0f, false),
    )
    "B156" -> listOf(
        VeilStroke("M2 19 9.6 5q.6-1.5 1.4 0l5 9 2.3-4.2q.6-1 1.1 0l3.4 9.2ZM7 10l2 1.5 1.5-1 1.5 1 1.6-1.6M16 14l2.7 5", false, true, 1.0f, 0f, false),
    )
    "B157" -> listOf(
        VeilStroke("M6 3.5h12q3 0 3 3v11q0 3-3 3H6q-3 0-3-3v-11q0-3 3-3ZM7 8l4 4-4 4m6 0h4", false, true, 1.0f, 0f, false),
    )
    "B158" -> listOf(
        VeilStroke("M5 5a2 2 0 1 1 4 0 2 2 0 0 1-4 0ZM5 19a2 2 0 1 1 4 0 2 2 0 0 1-4 0ZM15 6a2 2 0 1 1 4 0 2 2 0 0 1-4 0ZM7 7v10m0-2c1-5 9-1 10-7", false, true, 1.0f, 0f, false),
    )
    "B159" -> listOf(
        VeilStroke("M8 3h8m-6 0v6L4 18q-1.3 3 2.1 3h11.8q3.4 0 2.1-3l-6-9V3M8 13h8", false, true, 1.0f, 0f, false),
    )
    "B160" -> listOf(
        VeilStroke("M4 6.5 7.5 3 15 3l5.5 5.5-4.4 4.4L11 8M13.5 10.5 5 21l-2-2.1 8.5-10.5M16 14l5.5-5.5", false, true, 1.0f, 0f, false),
    )
    "B161" -> listOf(
        VeilStroke("M10 4H4v6a2.6 2.6 0 1 1 0 5v5h6a2.6 2.6 0 1 0 5 0h5v-6a2.6 2.6 0 1 0 0-5V4h-5a2.6 2.6 0 1 1-5 0Z", false, true, 1.0f, 0f, false),
    )
    "B162" -> listOf(
        VeilStroke("M4 5l7 7-7 7m8-1h8", false, true, 1.0f, 0f, false),
    )
    "B163" -> listOf(
        VeilStroke("M5 3h14q2 0 2 2v3q0 2-2 2H5q-2 0-2-2V5q0-2 2-2Zm0 11h14q2 0 2 2v3q0 2-2 2H5q-2 0-2-2v-3q0-2 2-2ZM6.8 6.5h.5m-.5 11h.5M14 6.5h3m-3 11h3", false, true, 1.0f, 0f, false),
    )
    "B164" -> listOf(
        VeilStroke("M7 5h10q2 0 2 2v10q0 2-2 2H7q-2 0-2-2V7q0-2 2-2ZM9 9h6v6H9zM9 2v3m6-3v3M9 19v3m6-3v3M2 9h3m-3 6h3m14-6h3m-3 6h3", false, true, 1.0f, 0f, false),
    )
    "B165" -> listOf(
        VeilStroke("M2.5 14l3-8q.5-1.5 2-1.5h9q1.5 0 2 1.5l3 8v3q0 2.5-2.5 2.5H5q-2.5 0-2.5-2.5ZM3 13h18M6.5 16.2h.2m3.1 0h.2", false, true, 1.0f, 0f, false),
    )
    "B166" -> listOf(
        VeilStroke("M9 4H5q-2 0-2 2v11q0 2 2 2h14q2 0 2-2V6q0-2-2-2h-5M2 12h5l2.5-4.5 4.6 8.2L17 11h5", false, true, 1.0f, 0f, false),
    )
    "B167" -> listOf(
        VeilStroke("M3 9V5q0-2 2-2h4m6 0h4q2 0 2 2v4m0 6v4q0 2-2 2h-4m-6 0H5q-2 0-2-2v-4M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z", false, true, 1.0f, 0f, false),
    )
    "B168" -> listOf(
        VeilStroke("M12 2v20M8.5 5H5Q3 5 3 7v10q0 2 2 2h3.5M15.5 5H19q2 0 2 2v10q0 2-2 2h-3.5M7 10v4m10-4v4", false, true, 1.0f, 0f, false),
    )
    "B169" -> listOf(
        VeilStroke("M2 5c4-1.3 6-1.3 10 .7 4-2 6-2 10-.7v14c-4-1.3-6-1.3-10 .7-4-2-6-2-10-.7ZM12 5.7v14", false, true, 1.0f, 0f, false),
    )
    "B170" -> listOf(
        VeilStroke("M17 3H6Q4 3 4 5v14q0 2 2 2h8l6-6V6q0-3-3-3ZM14 21v-4q0-2 2-2h4M8 8h8m-8 4h4", false, true, 1.0f, 0f, false),
    )
    "B171" -> listOf(
        VeilStroke("M9 5c-4 1.9-6 5.7-6 10.8 0 2 1.2 3.2 3.4 3.2S10 17.6 10 15.4C10 13 8.4 12 6.5 12 7 9.5 8.2 8.3 10 7ZM20 5c-4 1.9-6 5.7-6 10.8 0 2 1.2 3.2 3.4 3.2S21 17.6 21 15.4C21 13 19.4 12 17.5 12 18 9.5 19.2 8.3 21 7Z", false, true, 1.0f, 0f, false),
    )
    "B172" -> listOf(
        VeilStroke("M3 4h1.8v5m-2 0h4m-4 6c0-2.8 4-2.8 4 0 0 1.7-3.6 2.9-4 5h4.4M11 6h10m-10 6h10m-10 6h10", false, true, 1.0f, 0f, false),
    )
    "B173" -> listOf(
        VeilStroke("M2 19 8.6 4l6.2 15M4.7 13.5h8M16 12q5-3 5 1v6m0-5c-7-.8-5.5 7.9 0 3.6", false, true, 1.0f, 0f, false),
    )
    "B174" -> listOf(
        VeilStroke("M3 21 15 9m-5 9H5l.5-6L14 3.5a4.7 4.7 0 0 1 6.5 6.5L17 13.6h-3l1 1.6-2.8 2.8Z", false, true, 1.0f, 0f, false),
    )
    "B175" -> listOf(
        VeilStroke("M13 3l8 8m-9.1-7.2-4 5.7L4 10l10 10 .5-3.9 5.7-4M9 15l-6 6", false, true, 1.0f, 0f, false),
    )
    "B176" -> listOf(
        VeilStroke("M5 5h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V7q0-2 2-2Zm-2 5h18M8 3v4m8-4v4M8 15h8m-8-1.5v3m8-3v3", false, true, 1.0f, 0f, false),
    )
    "B177" -> listOf(
        VeilStroke("M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2ZM7.5 8.8h9m-9 4.1h5", false, true, 1.0f, 0f, false),
    )
    "B178" -> listOf(
        VeilStroke("M4 3.5h16q1 0 1 1v12q0 1-1 1h-9L5 21v-3.5H4q-1 0-1-1v-12q0-1 1-1ZM7 8h10m-10 5h6", false, true, 1.0f, 0f, false),
    )
    "B179" -> listOf(
        VeilStroke("M3 19.5h6M5 16l4-12h2l4 12m-9-4h8m-1 6.5 3 3 5.5-6.5", false, true, 1.0f, 0f, false),
    )
    "B180" -> listOf(
        VeilStroke("M3 12h18M7 5l13 7L7 19M3 5h4M3 19h4M11 2c-4 4-4 16 0 20 4-4 4-16 0-20Z", false, true, 1.0f, 0f, false),
    )
    else -> error("Unknown Veil icon $id")
}

private fun forge(id: String): List<VeilStroke> = when (id) {
    "F01" -> listOf(
        VeilStroke("M6.4 12a5.6 5.6 0 1 0 11.2 0a5.6 5.6 0 1 0 -11.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.5 12.1C-.7 18 2.9 21 11.6 16.2c9-5 13.7-12.7 5.6-10.1m1.3-3-2.9 3.3 3.9 1.1", false, true, 1.0f, 0f, false),
    )
    "F02" -> listOf(
        VeilStroke("M7.5 12V6.5a1.6 1.6 0 0 1 3.2 0V3.9a1.65 1.65 0 0 1 3.3 0v2a1.6 1.6 0 0 1 3.2 0v2.6a1.6 1.6 0 0 1 3.2 0v6.3q0 4-3 6.1H9.7Q7 20 3.1 13.3c-1.6-2.9.9-4.3 2.8-2.5L7.5 12Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.7 6v4M14 5.5v4.4M17.2 8v3", false, true, 1.0f, 0f, false),
    )
    "F03" -> listOf(
        VeilStroke("M2.8 10.4a7.6 7.6 0 1 0 15.2 0a7.6 7.6 0 1 0 -15.2 0ZM16 16l5.3 5.3", false, true, 1.0f, 0f, false),
        VeilStroke("M7.1 13.6l6.5-6.5m-3.1 0h3.1v3.1m-3.4 3.4H7.1v-3.1", false, true, 1.0f, 0f, false),
    )
    "F04" -> listOf(
        VeilStroke("M3 8V5q0-2 2-2h3m8 0h3q2 0 2 2v3m0 8v3q0 2-2 2h-3m-8 0H5q-2 0-2-2v-3", false, true, 1.0f, 0f, false),
        VeilStroke("M7.8 7h4q1.1 0 1.1 1.1v4.1q0 1.1 -1.1 1.1h-4q-1.1 0 -1.1 -1.1v-4.1q0 -1.1 1.1 -1.1Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12.5 11.3h3.7q1.1 0 1.1 1.1v3.7q0 1.1 -1.1 1.1h-3.7q-1.1 0 -1.1 -1.1v-3.7q0 -1.1 1.1 -1.1Z", false, true, 1.0f, 0f, false),
    )
    "F05" -> listOf(
        VeilStroke("M3 8V5q0-2 2-2h3m8 0h3q2 0 2 2v3m0 8v3q0 2-2 2h-3m-8 0H5q-2 0-2-2v-3", false, true, 1.0f, 0f, false),
        VeilStroke("M7 12a5 5 0 1 0 10 0a5 5 0 1 0 -10 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.45 12a1.55 1.55 0 1 0 3.1 0a1.55 1.55 0 1 0 -3.1 0Z", true, false, 1.0f, 0f, false),
    )
    "F06" -> listOf(
        VeilStroke("M5.4 7.6h9.7q1.4 0 1.4 1.4v9.7q0 1.4 -1.4 1.4h-9.7q-1.4 0 -1.4 -1.4v-9.7q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4.6 8 9 3.7h10.2q1.2 0 1.2 1.2V16l-4.2 3.8M16 8l4-4", false, true, 1.0f, 0f, false),
    )
    "F07" -> listOf(
        VeilStroke("M3.5 4 20.5 8v8l-17 4ZM12 6v12", false, true, 1.0f, 0f, false),
        VeilStroke("M3.5 12h17M16.8 7.4v9.2", false, true, 1.0f, 0f, false),
    )
    "F08" -> listOf(
        VeilStroke("M4.4 3h4.3q1.4 0 1.4 1.4v4.3q0 1.4 -1.4 1.4h-4.3q-1.4 0 -1.4 -1.4v-4.3q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4.4 13.9h4.3q1.4 0 1.4 1.4v4.3q0 1.4 -1.4 1.4h-4.3q-1.4 0 -1.4 -1.4v-4.3q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.3 13.9h4.3q1.4 0 1.4 1.4v4.3q0 1.4 -1.4 1.4h-4.3q-1.4 0 -1.4 -1.4v-4.3q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.3 3h4.3q1.4 0 1.4 1.4v4.3q0 1.4 -1.4 1.4h-4.3q-1.4 0 -1.4 -1.4v-4.3q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.3 3h4.3q1.4 0 1.4 1.4v4.3q0 1.4 -1.4 1.4h-4.3q-1.4 0 -1.4 -1.4v-4.3q0 -1.4 1.4 -1.4Z", true, false, 0.18f, 0f, false),
    )
    "F09" -> listOf(
        VeilStroke("M12 13.5 3 19m.7-4.2L3 19l4.3.9M12 13.5l9 5.5m-.7-4.2L21 19l-4.3.9", false, true, 1.0f, 0f, false),
        VeilStroke("M12 13.5V2.5M9 5.7l3-3.2 3 3.2", false, true, 1.0f, 0f, false),
    )
    "F10" -> listOf(
        VeilStroke("M5.4 5.6a9.3 9.3 0 1 1-2.3 9.5M5.5 2.1v4.2h4.2", false, true, 1.0f, 0f, false),
        VeilStroke("M7.2 12.3 12 7.5l4.8 4.8L12 17Z", false, true, 1.0f, 0f, false),
    )
    "F11" -> listOf(
        VeilStroke("M4.7 12.3h5.6q1.4 0 1.4 1.4v5.6q0 1.4 -1.4 1.4h-5.6q-1.4 0 -1.4 -1.4v-5.6q0 -1.4 1.4 -1.4ZM3.3 8V4.7q0-1.4 1.5-1.4h3.5M15.5 20.7h3.7q1.5 0 1.5-1.5v-3.5", false, true, 1.0f, 0f, false),
        VeilStroke("M11.9 12.1l8.6-8.6M14.5 3.4h6.1v6.1", false, true, 1.0f, 0f, false),
    )
    "F12" -> listOf(
        VeilStroke("M4.9 12a7.1 7.1 0 1 0 14.2 0a7.1 7.1 0 1 0 -14.2 0ZM2 12h4.7M17.3 12H22M12 2v4.7M12 17.3V22", false, true, 1.0f, 0f, false),
        VeilStroke("M9.6 12a2.4 2.4 0 1 0 4.8 0a2.4 2.4 0 1 0 -4.8 0Z", true, false, 1.0f, 0f, false),
    )
    "F13" -> listOf(
        VeilStroke("M3 11.7 10 8l7.1 3.7V19L10 22l-7-3ZM3 11.7l7 3.7 7.1-3.7M10 15.4V22", false, true, 1.0f, 0f, false),
        VeilStroke("M16.7 8 21 5.8M18 3.8l3 2-.3 3.4M10 7.7V2M7.6 4.5 10 2l2.4 2.5", false, true, 1.0f, 0f, false),
    )
    "F14" -> listOf(
        VeilStroke("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0ZM3 12h18", false, true, 1.0f, 0f, false),
        VeilStroke("M12 3C5.9 7.5 5.9 16.5 12 21 18.1 16.5 18.1 7.5 12 3Z", false, true, 1.0f, 0f, false),
    )
    "F15" -> listOf(
        VeilStroke("M4.2 4.3v7.4a6.7 6.7 0 0 0 13.4 0V4.3H13v7.3a2.1 2.1 0 0 1-4.2 0V4.3ZM4.3 8h4.3M13 8h4.5", false, true, 1.0f, 0f, false),
        VeilStroke("M17.5 19.7a2.1 2.1 0 1 0 4.2 0a2.1 2.1 0 1 0 -4.2 0Z", true, false, 1.0f, 0f, false),
    )
    "F16" -> listOf(
        VeilStroke("M3 7.5h17.6M3 16.5h7.6M7.5 3v17.8M16.5 3v7.6", false, true, 1.0f, 0f, false),
        VeilStroke("M13 16.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.5 11.7V13m0 7v1.4m-4.8-4.9H13m7 0h1.4", false, true, 1.0f, 0f, false),
    )
    "F17" -> listOf(
        VeilStroke("M3 6.6 10 3l7 3.6v7.8L10 18l-7-3.6ZM3 6.6l7 3.8 7-3.8M10 10.4V18", false, true, 1.0f, 0f, false),
        VeilStroke("M15.7 18.7h6M18.7 15.7v6", false, true, 1.0f, 0f, false),
    )
    "F18" -> listOf(
        VeilStroke("M3 8V5q0-2 2-2h3m8 0h3q2 0 2 2v3m0 8v3q0 2-2 2h-3m-8 0H5q-2 0-2-2v-3", false, true, 1.0f, 0f, false),
        VeilStroke("M7.7 8.5h2.1q1 0 1 1v5q0 1 -1 1h-2.1q-1 0 -1 -1v-5q0 -1 1 -1Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14.2 8.5h2.1q1 0 1 1v5q0 1 -1 1h-2.1q-1 0 -1 -1v-5q0 -1 1 -1Z", false, true, 1.0f, 0f, false),
    )
    "F19" -> listOf(
        VeilStroke("M4.4 14.6h4.2q1.4 0 1.4 1.4v3.3q0 1.4 -1.4 1.4h-4.2q-1.4 0 -1.4 -1.4v-3.3q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.4 3h4.2q1.4 0 1.4 1.4v3.3q0 1.4 -1.4 1.4h-4.2q-1.4 0 -1.4 -1.4v-3.3q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6.5 11V6.1h4.2M9 3.9 11.3 6 9 8.5", false, true, 1.0f, 0f, false),
    )
    "F20" -> listOf(
        VeilStroke("M9.6 6.2l1.7-1.7a5.75 5.75 0 0 1 8.2 8.1l-2 2M14.2 17.6l-1.6 1.7a5.75 5.75 0 0 1-8.2-8l2-2.1", false, true, 1.0f, 0f, false),
        VeilStroke("M5 2.5l1.5 3M2.5 5l3 1.5m13 12 1.5 3m-2.5-4 3.7 1.7M9 15l6-6", false, true, 1.0f, 0f, false),
    )
    "F21" -> listOf(
        VeilStroke("M3.3 7.2 12 2.5l8.7 4.7v9.6L12 21.5l-8.7-4.7ZM3.3 7.2 12 12l8.7-4.8M12 12v9.5", false, true, 1.0f, 0f, false),
        VeilStroke("M8 5.1l8.5 4.5V14l-4.3 2.4", false, true, 1.0f, 0f, false),
    )
    "F22" -> listOf(
        VeilStroke("M3 6.6 10 3l7 3.6v7.8L10 18l-7-3.6ZM3 6.6l7 3.8 7-3.8M10 10.4V18", false, true, 1.0f, 0f, false),
        VeilStroke("M14.6 18.7l2.2 2.2 4.8-5.5", false, true, 1.0f, 0f, false),
    )
    "F23" -> listOf(
        VeilStroke("M3 8l6-3.5L15 8v7l-6 3.5L3 15ZM3 8l6 3.5L15 8M9 11.5v7", false, true, 1.0f, 0f, false),
        VeilStroke("M18.3 10.2Q25 16.9 15 20.4M15 17v3.5h3.6", false, true, 1.0f, 0f, false),
    )
    "F24" -> listOf(
        VeilStroke("M2 12Q6 5 12 5t10 7q-4 7-10 7T2 12Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.4 12 12 8.2l3.6 3.8-3.6 3.8Z", false, true, 1.0f, 0f, false),
    )
    "F25" -> listOf(
        VeilStroke("M3.7 6.7 12 3l8.3 3.7v10.1L12 21l-8.3-4.2ZM3.7 6.7 12 11l8.3-4.3M12 11v10", false, true, 1.0f, 0f, false),
        VeilStroke("M9.5 11a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0ZM1.8 6.7a1.9 1.9 0 1 0 3.8 0a1.9 1.9 0 1 0 -3.8 0ZM18.4 6.7a1.9 1.9 0 1 0 3.8 0a1.9 1.9 0 1 0 -3.8 0Z", true, false, 1.0f, 0f, false),
    )
    "F26" -> listOf(
        VeilStroke("M3.7 6.7 12 3l8.3 3.7v10.1L12 21l-8.3-4.2ZM12 11v10", false, true, 1.0f, 0f, false),
        VeilStroke("M3.7 6.7 12 11l8.3-4.3", false, true, 1.0f, 0f, false),
        VeilStroke("M3.3 5.3 12 9.6l8.7-4.3v2.6L12 12.5 3.3 7.9Z", true, false, 1.0f, 0f, false),
    )
    "F27" -> listOf(
        VeilStroke("M3.7 6.7 12 3l8.3 3.7v10.1L12 21l-8.3-4.2ZM12 11v10", false, true, 1.0f, 0f, false),
        VeilStroke("M3.7 6.7 12 11l8.3-4.3", false, true, 1.0f, 0f, false),
        VeilStroke("M3.7 6.7 12 3l8.3 3.7L12 11Z", true, false, 1.0f, 0f, false),
    )
    "F28" -> listOf(
        VeilStroke("M3.3 7.2 12 2.5l8.7 4.7v9.6L12 21.5l-8.7-4.7ZM3.3 7.2 12 12l8.7-4.8M12 12v9.5", false, true, 1.0f, 0f, false),
        VeilStroke("M3.4 16.9 12 12l8.6 4.9M12 3v9M3.4 7.4 12 21l8.5-13.5", false, true, 1.0f, 0f, false),
    )
    "F29" -> listOf(
        VeilStroke("M2.5 13.5 12 9l9.5 4.5L12 18Zm0 0v4L12 22l9.5-4.5v-4M12 18v4", false, true, 1.0f, 0f, false),
        VeilStroke("M12 13V2M8.5 5.5 12 2l3.5 3.5", false, true, 1.0f, 0f, false),
    )
    "F30" -> listOf(
        VeilStroke("M3.5 19V5.1q0-1.5 1.5-1.5H13M20.5 11v8q0 1.5-1.5 1.5H5q-1.5 0-1.5-1.5", false, true, 1.0f, 0f, false),
        VeilStroke("M13 3.6l7.5 7.5M8 3.6l12.5 12.5", false, true, 1.0f, 0f, false),
        VeilStroke("M8 3.6h5l7.5 7.5v5Z", true, false, 0.18f, 0f, false),
    )
    "F31" -> listOf(
        VeilStroke("M3 7 12 3l9 4v10l-9 4-9-4ZM3 7l9 4 9-4M12 11v10", false, true, 1.0f, 0f, false),
        VeilStroke("M3 12l9 4 9-4-9-4Z", false, true, 1.0f, 0f, false),
    )
    "F32" -> listOf(
        VeilStroke("M8.7 10 2 14l10 6 10-6-6.7-4M6.5 11.5l10 5", false, true, 1.0f, 0f, false),
        VeilStroke("M12 14V2.5M9 5.4l3-3 3 3", false, true, 1.0f, 0f, false),
    )
    "F33" -> listOf(
        VeilStroke("M3 5h18M5 8h14", false, true, 1.0f, 0f, false),
        VeilStroke("M7 11 3 20m-1-3.3L3 20l3.4-1.1M13 11l-4 9m-1-3.3L9 20l3.4-1.1M19 11l-4 9m-1-3.3L15 20l3.4-1.1", false, true, 1.0f, 0f, false),
    )
    "F34" -> listOf(
        VeilStroke("M7.2 12a4.8 4.8 0 1 0 9.6 0a4.8 4.8 0 1 0 -9.6 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 2v2.6M12 19.4V22M2 12h2.6M19.4 12H22M5 5l1.9 1.9M17.1 17.1 19 19M5 19l1.9-1.9M17.1 6.9 19 5", false, true, 1.0f, 0f, false),
    )
    "F35" -> listOf(
        VeilStroke("M3 8l5-5 5 3-7 7ZM5.8 13.2l7.4-7.4", false, true, 1.0f, 0f, false),
        VeilStroke("M9.2 14.8 15 21m-.4-11.7L21 15m-9.1-3.1 6.4 6.4", false, true, 1.0f, 0f, false),
    )
    "F36" -> listOf(
        VeilStroke("M3 5h18l-3.5 7H6.5ZM3 5V3m18 2V3", false, true, 1.0f, 0f, false),
        VeilStroke("M7 15l-1.5 5.5M12 15v5.5M17 15l1.5 5.5", false, true, 1.0f, 0f, false),
    )
    "F37" -> listOf(
        VeilStroke("M4.8 6h7.6q2.3 0 2.3 2.3v7.4q0 2.3 -2.3 2.3h-7.6q-2.3 0 -2.3 -2.3v-7.4q0 -2.3 2.3 -2.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14.7 10 21 6.7v10.6L14.7 14Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6.2 9.8h4.5", false, true, 1.0f, 0f, false),
    )
    "F38" -> listOf(
        VeilStroke("M10 4a8.5 8.5 0 1 0 9.3 9.4M10 4v9.4h9.3", false, true, 1.0f, 0f, false),
        VeilStroke("M13.3 3.1a8.2 8.2 0 0 1 7.6 7.1h-7.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M13.3 3.1a8.2 8.2 0 0 1 7.6 7.1h-7.6Z", true, false, 0.18f, 0f, false),
    )
    "F39" -> listOf(
        VeilStroke("M3 15V6q9-5 18 0v9Q12 10.5 3 15ZM3 15v3.5q9 4 18 0V15", false, true, 1.0f, 0f, false),
        VeilStroke("M14.25 8.3a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4.7 13.6 9 8.8l4 3.9", false, true, 1.0f, 0f, false),
    )
    "F40" -> listOf(
        VeilStroke("M3 13 12 17.5 21 13v4.4L12 22l-9-4.6Zm0 0 3.1-1.7M21 13l-3.1-1.7", false, true, 1.0f, 0f, false),
        VeilStroke("M8.8 8a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0 -6.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 2v1m-6.3 5H4.5m15 0h-1.2M7.8 3.8l-.9-.9m9.3.9.9-.9", false, true, 1.0f, 0f, false),
    )
    "F41" -> listOf(
        VeilStroke("M2.7 12a9.3 9.3 0 1 0 18.6 0a9.3 9.3 0 1 0 -18.6 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4 16Q14 18 19.8 7.3", false, true, 1.0f, 0f, false),
        VeilStroke("M6.6 10.1a5.9 5.9 0 0 1 4.3-3.8", false, true, 1.0f, 0f, false),
    )
    "F42" -> listOf(
        VeilStroke("M6 3h12q3 0 3 3v12q0 3 -3 3h-12q-3 0 -3 -3v-12q0 -3 3 -3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4 4h5v5H4Zm11 0h5v5h-5ZM9 9h6v6H9Zm-5 6h5v5H4Zm11 0h5v5h-5Z", true, false, 1.0f, 0f, false),
    )
    "F43" -> listOf(
        VeilStroke("M9.3 3.2A9.1 9.1 0 1 0 21 12M6.2 17.5l7.5-7.5M10.7 20.9l9-9", false, true, 1.0f, 0f, false),
        VeilStroke("M16.6 1.6q0 4.6 4.6 4.6q-4.6 0 -4.6 4.6q0 -4.6 -4.6 -4.6q4.6 0 4.6 -4.6Z", false, true, 1.0f, 0f, false),
    )
    "F44" -> listOf(
        VeilStroke("M2.7 12a9.3 9.3 0 1 0 18.6 0a9.3 9.3 0 1 0 -18.6 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6 10a1 1 0 1 0 2 0a1 1 0 1 0 -2 0ZM11 10a1 1 0 1 0 2 0a1 1 0 1 0 -2 0ZM16 10a1 1 0 1 0 2 0a1 1 0 1 0 -2 0ZM8.3 14a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0 -2.4 0ZM13.3 14a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0 -2.4 0ZM6.5 17a1 1 0 1 0 2 0a1 1 0 1 0 -2 0ZM11 18.1a1 1 0 1 0 2 0a1 1 0 1 0 -2 0ZM15.5 17a1 1 0 1 0 2 0a1 1 0 1 0 -2 0ZM8.84 6.5a0.76 0.76 0 1 0 1.52 0a0.76 0.76 0 1 0 -1.52 0ZM13.64 6.5a0.76 0.76 0 1 0 1.52 0a0.76 0.76 0 1 0 -1.52 0Z", true, false, 1.0f, 0f, false),
    )
    "F45" -> listOf(
        VeilStroke("M4 8l5.5-3 5.4 3v6l-5.4 3L4 14Zm0 0 5.5 3L15 8M9.5 11v6M2.5 21H21", false, true, 1.0f, 0f, false),
        VeilStroke("M19.2 3v13m-2.3-2.4 2.3 2.7 2.3-2.7", false, true, 1.0f, 0f, false),
    )
    "F46" -> listOf(
        VeilStroke("M6 8.9 12 5.7l6 3.2v6.3l-6 3.1-6-3.1ZM6 9l6 3 6-3M12 12v6", false, true, 1.0f, 0f, false),
        VeilStroke("M3 7V5q0-2 2-2h3m8 0h3q2 0 2 2v3m0 8v3q0 2-2 2h-3m-8 0H5q-2 0-2-2v-3", false, true, 1.0f, 0f, false),
    )
    "F47" -> listOf(
        VeilStroke("M6 12a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3 8V5q0-2 2-2h3m8 0h3q2 0 2 2v3m0 8v3q0 2-2 2h-3m-8 0H5q-2 0-2-2v-3", false, true, 1.0f, 0f, false),
        VeilStroke("M6 12q6 4 12 0", false, true, 1.0f, 0f, false),
    )
    "F48" -> listOf(
        VeilStroke("M6.4 3h11.2q3.4 0 3.4 3.4v11.2q0 3.4 -3.4 3.4h-11.2q-3.4 0 -3.4 -3.4v-11.2q0 -3.4 3.4 -3.4Z", false, true, 1.0f, 0f, true),
        VeilStroke("M13 4.8 7.6 13h3.7l-.8 6.1 6-9h-4.1Z", true, false, 1.0f, 0f, false),
    )
    "F49" -> listOf(
        VeilStroke("M3.4 18a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.5 5.8a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.7 15.3l3.1-6.5 6.7-2.9M8.8 18.2l6.4-3 3-6.7M8.8 8.8l6.4 6.4", false, true, 1.0f, 0f, false),
    )
    "F50" -> listOf(
        VeilStroke("M11 2.8 2.6 11l8.4 8.3 8.3-8.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.5 11h7M11 7.5v7", false, true, 1.0f, 0f, false),
    )
    "F51" -> listOf(
        VeilStroke("M3 3v18h18M4 17c10 0 6-11 16-11", false, true, 1.0f, 0f, false),
        VeilStroke("M10.1 12.1a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4.5 6.1a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0ZM17.2 17.4a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M6 6.1l4.5 4.5M13 13.1l5.7 4.3", false, true, 1.0f, 0f, false),
    )
    "F52" -> listOf(
        VeilStroke("M3 5.5h6.6m5 0H21M3 10h12m3.5 0H21M3 15h5m7 0h6M3 20h6.5m6.5 0h5", false, true, 1.0f, 0f, false),
        VeilStroke("M12 7v14M9.3 2.7h5.4L12 7Z", false, true, 1.0f, 0f, false),
    )
    "F53" -> listOf(
        VeilStroke("M4.5 4h5q1.5 0 1.5 1.5v3q0 1.5 -1.5 1.5h-5q-1.5 0 -1.5 -1.5v-3q0 -1.5 1.5 -1.5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14.5 14h5q1.5 0 1.5 1.5v3q0 1.5 -1.5 1.5h-5q-1.5 0 -1.5 -1.5v-3q0 -1.5 1.5 -1.5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14 6.8h4v4M16 9l2 2 2-2M10.2 17.3H6v-4m-2 2.1 2-2.2 2 2.2", false, true, 1.0f, 0f, false),
    )
    "F54" -> listOf(
        VeilStroke("M12 20.7H6q-2 0-2-2V5q0-2 2-2h8l5 5v4m-5-9v5h5M9.4 10l-2.2 2.2 2.2 2.2M12.5 10l2.2 2.2-2.2 2.2", false, true, 1.0f, 0f, false),
        VeilStroke("M15.4 18.4h6M18.4 15.4v6", false, true, 1.0f, 0f, false),
    )
    "F55" -> listOf(
        VeilStroke("M12 3v18M8 5H4.8Q3 5 3 7v10q0 2 1.8 2H8m8-14h3q2 0 2 2v10q0 2-2 2h-3", false, true, 1.0f, 0f, false),
        VeilStroke("M5.6 12h3.6M14.9 12h3.9m-2-2v4", false, true, 1.0f, 0f, false),
    )
    "F56" -> listOf(
        VeilStroke("M11.5 4H21M11.5 9h6M11.5 14H21M11.5 19h6", false, true, 1.0f, 0f, false),
        VeilStroke("M2.3 9a3.1 3.1 0 1 0 6.2 0a3.1 3.1 0 1 0 -6.2 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M5.4 15v5", false, true, 1.0f, 0f, false),
    )
    "F57" -> listOf(
        VeilStroke("M5.1 4h13.8q2.6 0 2.6 2.6v10.8q0 2.6 -2.6 2.6h-13.8q-2.6 0 -2.6 -2.6v-10.8q0 -2.6 2.6 -2.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9.8 7.8l6.9 4.2-6.9 4.2Z", true, false, 1.0f, 0f, false),
    )
    "F58" -> listOf(
        VeilStroke("M4.2 5.2v13.6L14.5 12Z", false, true, 1.0f, 0f, false),
        VeilStroke("M18 5v14", false, true, 1.0f, 0f, false),
    )
    "F59" -> listOf(
        VeilStroke("M5.1 4h13.8q2.6 0 2.6 2.6v10.8q0 2.6 -2.6 2.6h-13.8q-2.6 0 -2.6 -2.6v-10.8q0 -2.6 2.6 -2.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9.8 8.3h4.4q1.5 0 1.5 1.5v4.4q0 1.5 -1.5 1.5h-4.4q-1.5 0 -1.5 -1.5v-4.4q0 -1.5 1.5 -1.5Z", true, false, 1.0f, 0f, false),
    )
    "F60" -> listOf(
        VeilStroke("M5.1 3.5h13.8q2.6 0 2.6 2.6v11.8q0 2.6 -2.6 2.6h-13.8q-2.6 0 -2.6 -2.6v-11.8q0 -2.6 2.6 -2.6ZM12 15.8h5.1", false, true, 1.0f, 0f, false),
        VeilStroke("M6.5 8.1l3.6 3.8-3.6 3.8", false, true, 1.0f, 0f, false),
    )
    "F61" -> listOf(
        VeilStroke("M4.3 18.7a9.4 9.4 0 1 1 15.4 0M3 13h2.3M12 4v2.1M5.6 6.9 7 8.3M19 13h2", false, true, 1.0f, 0f, false),
        VeilStroke("M10.1 14a1.9 1.9 0 1 0 3.8 0a1.9 1.9 0 1 0 -3.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M13.4 12.6 18 7.8", false, true, 1.0f, 0f, false),
    )
    "F62" -> listOf(
        VeilStroke("M8 3h8m-6 0v6L4.1 18.2Q2.7 21 6 21h12q3.2 0 1.8-2.8L14 9V3", false, true, 1.0f, 0f, false),
        VeilStroke("M9.1 15.8l2 2.1 3.9-4.4", false, true, 1.0f, 0f, false),
    )
    "F63" -> listOf(
        VeilStroke("M21 8v8.6q0 1.9-2 1.9h-8m5 0v3m-3 0h6", false, true, 1.0f, 0f, false),
        VeilStroke("M2.5 17.5 10 10m-5.6-4.6L7.2 2.6h5L18 8.4l-4.2 4.2L7 5.5Z", false, true, 1.0f, 0f, false),
    )
    "F64" -> listOf(
        VeilStroke("M4 13v5q0 2 2 2h12q2 0 2-2v-5M8 16h8", false, true, 1.0f, 0f, false),
        VeilStroke("M12 13V2.5m-4 4L12 2.4l4 4.1", false, true, 1.0f, 0f, false),
    )
    else -> error("Unknown Veil icon $id")
}

private fun image(id: String): List<VeilStroke> = when (id) {
    "I01" -> listOf(
        VeilStroke("M14 4H5q-2 0-2 2v10q0 2 2 2h2v3l5-3h7q2 0 2-2v-5M7 9h4M7 13h8", false, true, 1.0f, 0f, false),
        VeilStroke("M18.4 2q0 3.7 3.7 3.7q-3.7 0 -3.7 3.7q0 -3.7 -3.7 -3.7q3.7 0 3.7 -3.7Z", false, true, 1.0f, 0f, false),
    )
    "I02" -> listOf(
        VeilStroke("M12 4H5Q3 4 3 6v12q0 2 2 2h14q2 0 2-2v-7M3.5 16.3l5-5 4.9 5L17 13l4 4", false, true, 1.0f, 0f, false),
        VeilStroke("M7 8.4a1.4 1.4 0 1 0 2.8 0a1.4 1.4 0 1 0 -2.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15 6h7m-3-3 3 3-3 3", false, true, 1.0f, 0f, false),
    )
    "I03" -> listOf(
        VeilStroke("M4.6 3h3.8q1.6 0 1.6 1.6v3.8q0 1.6 -1.6 1.6h-3.8q-1.6 0 -1.6 -1.6v-3.8q0 -1.6 1.6 -1.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4.6 14h3.8q1.6 0 1.6 1.6v3.8q0 1.6 -1.6 1.6h-3.8q-1.6 0 -1.6 -1.6v-3.8q0 -1.6 1.6 -1.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.6 14h3.8q1.6 0 1.6 1.6v3.8q0 1.6 -1.6 1.6h-3.8q-1.6 0 -1.6 -1.6v-3.8q0 -1.6 1.6 -1.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M17.5 2.1q0 4.3 4.3 4.3q-4.3 0 -4.3 4.3q0 -4.3 -4.3 -4.3q4.3 0 4.3 -4.3Z", false, true, 1.0f, 0f, false),
    )
    "I04" -> listOf(
        VeilStroke("M4 17Q0 11 7 6q3-1.9 9-2.9-.4 4.1-2 7M3 20q2-5 8-9", false, true, 1.0f, 0f, false),
        VeilStroke("M14.1 14.7h5.8q1.6 0 1.6 1.6v3.3q0 1.6 -1.6 1.6h-5.8q-1.6 0 -1.6 -1.6v-3.3q0 -1.6 1.6 -1.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14.3 14.3v-1q0-2.7 2.7-2.7t2.7 2.7v1", false, true, 1.0f, 0f, false),
    )
    "I05" -> listOf(
        VeilStroke("M4.5 4h8q2 0 2 2v8q0 2 -2 2h-8q-2 0 -2 -2v-8q0 -2 2 -2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3 13 6.8 9.7l5.8 6.3", false, true, 1.0f, 0f, false),
        VeilStroke("M11.5 8h8q2 0 2 2v8q0 2 -2 2h-8q-2 0 -2 -2v-8q0 -2 2 -2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M11.5 8h8q2 0 2 2v8q0 2 -2 2h-8q-2 0 -2 -2v-8q0 -2 2 -2Z", true, false, 0.18f, 0f, false),
    )
    "I06" -> listOf(
        VeilStroke("M3.5 9h3.6q1.3 0 1.3 1.3v3.4q0 1.3 -1.3 1.3h-3.6q-1.3 0 -1.3 -1.3v-3.4q0 -1.3 1.3 -1.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.3 3h3.8q1.3 0 1.3 1.3v3.4q0 1.3 -1.3 1.3h-3.8q-1.3 0 -1.3 -1.3v-3.4q0 -1.3 1.3 -1.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M16.3 15h3.8q1.3 0 1.3 1.3v3.4q0 1.3 -1.3 1.3h-3.8q-1.3 0 -1.3 -1.3v-3.4q0 -1.3 1.3 -1.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.5 12h1.2q2 0 2-2V8q0-2 2-2H15M9.7 12q2 0 2 2v2q0 2 2 2H15", false, true, 1.0f, 0f, false),
    )
    "I07" -> listOf(
        VeilStroke("M3.1 10a9.2 9.2 0 1 1 1.1 6m-1-10.5v4.7h4.6", false, true, 1.0f, 0f, false),
        VeilStroke("M12.3 8q0 4 4 4q-4 0 -4 4q0 -4 -4 -4q4 0 4 -4Z", false, true, 1.0f, 0f, false),
    )
    "I08" -> listOf(
        VeilStroke("M13.3 3H5.6Q4 3 4 4.6V21l3-1.8 3 1.8 2.2-1.4M7.6 7.5H15M7.6 11h3M18 7.4V4.7Q18 3 16 3H13", false, true, 1.0f, 0f, false),
        VeilStroke("M12.1 16.2a4.9 4.9 0 1 0 9.8 0a4.9 4.9 0 1 0 -9.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.4 14.5 17 16.2l1.6-1.7M17 16.2v2", false, true, 1.0f, 0f, false),
    )
    "I09" -> listOf(
        VeilStroke("M2.3 8 12 3l9.7 5-9.7 5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.4 13 10 17", false, true, 1.0f, 0f, false),
        VeilStroke("M13.8 17.7h7.4M17.5 14v7.4", false, true, 1.0f, 0f, false),
    )
    "I10" -> listOf(
        VeilStroke("M3 9V6q0-2 2-2h4l2 2h8q2 0 2 2v10q0 2-2 2H5q-2 0-2-2V9Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6.4 11.2 12 8.6l5.6 2.6L12 14ZM6.4 14.6l5.6 2.7 5.6-2.7", false, true, 1.0f, 0f, false),
    )
    "I11" -> listOf(
        VeilStroke("M2.6 11v7.3q0 2.7 2.6 2.7H14", false, true, 1.0f, 0f, false),
        VeilStroke("M9.7 3h8.6q2.7 0 2.7 2.7v8.6q0 2.7 -2.7 2.7h-8.6q-2.7 0 -2.7 -2.7v-8.6q0 -2.7 2.7 -2.7Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10 10l4-2.2 4 2.2-4 2.2Z", false, true, 1.0f, 0f, false),
    )
    "I12" -> listOf(
        VeilStroke("M6 10.5l-3.5 1.7L12 17l9.5-4.8-3.5-1.7M2.5 16.8l9.5 4.7 9.5-4.7", false, true, 1.0f, 0f, false),
        VeilStroke("M12 2v10.6m-3.4-3.4 3.4 3.5 3.4-3.5", false, true, 1.0f, 0f, false),
    )
    "I13" -> listOf(
        VeilStroke("M2.3 8 12 3l9.7 5-9.7 5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M2.5 12l9.5 5 9.5-5", false, true, 1.0f, 0f, false),
        VeilStroke("M3 20.7h18", false, true, 1.0f, 0f, false),
    )
    "I14" -> listOf(
        VeilStroke("M4.9 13.5h10.6q1.4 0 1.4 1.4v4.4q0 1.4 -1.4 1.4h-10.6q-1.4 0 -1.4 -1.4v-4.4q0 -1.4 1.4 -1.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14.5 3h5q1.5 0 1.5 1.5v4q0 1.5 -1.5 1.5h-5q-1.5 0 -1.5 -1.5v-4q0 -1.5 1.5 -1.5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M4 3.5v3q0 2.5 2.5 2.5H10M7.5 6.5 10 9l-2.5 2.5", false, true, 1.0f, 0f, false),
    )
    "I15" -> listOf(
        VeilStroke("M1.8 12a6.6 6.6 0 1 0 13.2 0a6.6 6.6 0 1 0 -13.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9 12a6.6 6.6 0 1 0 13.2 0a6.6 6.6 0 1 0 -13.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 6.5q6 5.5 0 11-6-5.5 0-11Z", true, false, 0.18f, 0f, false),
    )
    "I16" -> listOf(
        VeilStroke("M10 21H5q-2 0-2-2V5q0-2 2-2h14q2 0 2 2v3M3 9h12M9 3v12M3 15h6M15 3v6", false, true, 1.0f, 0f, false),
        VeilStroke("M13.9 14.4h5.9q1.6 0 1.6 1.6v3.6q0 1.6 -1.6 1.6h-5.9q-1.6 0 -1.6 -1.6v-3.6q0 -1.6 1.6 -1.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M14 14v-1.3a2.85 2.85 0 0 1 5.7 0V14", false, true, 1.0f, 0f, false),
    )
    "I17" -> listOf(
        VeilStroke("M4.8 4h14.4q1.8 0 1.8 1.8v12.4q0 1.8 -1.8 1.8h-14.4q-1.8 0 -1.8 -1.8v-12.4q0 -1.8 1.8 -1.8Z", false, true, 1.0f, 0f, true),
        VeilStroke("M3 7V4h3M18 20h3v-3", false, true, 1.0f, 0f, false),
    )
    "I18" -> listOf(
        VeilStroke("M2.5 12a9.5 7.7 0 1 0 19 0a9.5 7.7 0 1 0-19 0Z", false, true, 1.0f, 0f, true),
        VeilStroke("M0.9 12a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0ZM19.9 12a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0Z", true, false, 1.0f, 0f, false),
    )
    "I19" -> listOf(
        VeilStroke("M5.3 15.3C-2.5 10.8 5.5 2.5 13 3.6 24 4.5 24 16.1 10 16.8", false, true, 1.0f, 0f, false),
        VeilStroke("M5.4 16.6a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.6 19q1.3 3.5 5.7 1.4", false, true, 1.0f, 0f, false),
    )
    "I20" -> listOf(
        VeilStroke("M3.5 8 14 3l6.8 9.2L13 20.9 4 17.5Z", false, true, 1.0f, 0f, false),
        VeilStroke("M1.8 8a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0ZM12.3 3.2a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0ZM19.1 12.2a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0ZM11.3 20.6a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0ZM2.3 17.5a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0Z", true, false, 1.0f, 0f, false),
    )
    "I21" -> listOf(
        VeilStroke("M3 18.3 14.7 6.6l2.8 2.8L5.8 21.1H3ZM12 9.4l2.6 2.6", false, true, 1.0f, 0f, false),
        VeilStroke("M6.8 3.2q0 3.3 3.3 3.3q-3.3 0 -3.3 3.3q0 -3.3 -3.3 -3.3q3.3 0 3.3 -3.3Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.7 16.9h5.2M18.3 14.3v5.2", false, true, 1.0f, 0f, false),
        VeilStroke("M18.8 5.4 21 3.1", false, true, 1.0f, 0f, false),
    )
    "I22" -> listOf(
        VeilStroke("M3 8V5q0-2 2-2h3m8 0h3q2 0 2 2v3m0 8v3q0 2-2 2h-3m-8 0H5q-2 0-2-2v-3", false, true, 1.0f, 0f, false),
        VeilStroke("M9.2 9.7a2.8 2.8 0 1 0 5.6 0a2.8 2.8 0 1 0 -5.6 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.2 17.6Q8 14.4 12 14.4t4.8 3.2", false, true, 1.0f, 0f, false),
    )
    "I23" -> listOf(
        VeilStroke("M5 3h14q2 0 2 2v14q0 2 -2 2h-14q-2 0 -2 -2v-14q0 -2 2 -2Z", false, true, 1.0f, 0f, true),
        VeilStroke("M6.2 17.8 17.8 6.2", false, true, 1.0f, 0f, false),
        VeilStroke("M8 17.8h9.8V8Z", true, false, 1.0f, 0f, false),
    )
    "I24" -> listOf(
        VeilStroke("M2.9 20.9 15.1 8.7m-9.2 9.4L6 12l7.7-7.6a4.5 4.5 0 0 1 6.1 6.4L17 13.6h-3.1v3.2l-1.3 1.3H6", false, true, 1.0f, 0f, false),
        VeilStroke("M14.4 20.3a1 1 0 1 0 2 0a1 1 0 1 0 -2 0ZM17.35 17.3a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0ZM20.2 14.3a0.8 0.8 0 1 0 1.6 0a0.8 0.8 0 1 0 -1.6 0Z", true, false, 1.0f, 0f, false),
    )
    "I25" -> listOf(
        VeilStroke("M4.9 4.7h14.2q2.2 0 2.2 2.2v10.2q0 2.2 -2.2 2.2h-14.2q-2.2 0 -2.2 -2.2v-10.2q0 -2.2 2.2 -2.2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.7 12a4.3 4.3 0 1 0 8.6 0a4.3 4.3 0 1 0 -8.6 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M7.7 12a4.3 4.3 0 1 0 8.6 0a4.3 4.3 0 1 0 -8.6 0Z", true, false, 0.18f, 0f, false),
    )
    "I26" -> listOf(
        VeilStroke("M2.8 10a7.2 7.2 0 1 0 14.4 0a7.2 7.2 0 1 0 -14.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.5 18.7h6.4M18.7 15.5v6.4", false, true, 1.0f, 0f, false),
    )
    "I27" -> listOf(
        VeilStroke("M2.8 10a7.2 7.2 0 1 0 14.4 0a7.2 7.2 0 1 0 -14.4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.4 18.7H22", false, true, 1.0f, 0f, false),
    )
    "I28" -> listOf(
        VeilStroke("M4.5 2.5h8.8q2 0 2 2v8.8q0 2 -2 2h-8.8q-2 0 -2 -2v-8.8q0 -2 2 -2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.7 8.7h8.8q2 0 2 2v8.8q0 2 -2 2h-8.8q-2 0 -2 -2v-8.8q0 -2 2 -2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9.55 8.7h4.9q0.85 0 0.85 0.85v4.9q0 0.85 -0.85 0.85h-4.9q-0.85 0 -0.85 -0.85v-4.9q0 -0.85 0.85 -0.85Z", true, false, 1.0f, 0f, false),
    )
    "I29" -> listOf(
        VeilStroke("M3.5 5H9M15 5h5.5M3.5 12H21M3.5 19H9m6 0h5.5", false, true, 1.0f, 0f, false),
        VeilStroke("M10 5a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10 19a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 7v10", false, true, 1.0f, 0f, false),
        VeilStroke("M10.25 12a1.75 1.75 0 1 0 3.5 0a1.75 1.75 0 1 0 -3.5 0Z", true, false, 1.0f, 0f, false),
    )
    "I30" -> listOf(
        VeilStroke("M19.8 8.7a9 9 0 1 0 0 6.6", false, true, 1.0f, 0f, false),
        VeilStroke("M7.9 12a3.6 3.6 0 1 0 7.2 0a3.6 3.6 0 1 0 -7.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.1 12h4.4", false, true, 1.0f, 0f, false),
        VeilStroke("M18.9 12a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0Z", true, false, 1.0f, 0f, false),
    )
    "I31" -> listOf(
        VeilStroke("M9 13 17.8 3.7c2.4-2.4 5 .1 2.5 2.7L12 15.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9 13q-4.5.4-4.5 4.2 0 2.5-2.4 3.1Q12 22 12 15.6Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9 13q-4.5.4-4.5 4.2 0 2.5-2.4 3.1Q12 22 12 15.6Z", true, false, 0.18f, 0f, false),
    )
    "I32" -> listOf(
        VeilStroke("M2 12Q6 5.2 12 5.2T22 12q-4 6.8-10 6.8T2 12Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 8.3a3.7 3.7 0 0 0 0 7.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 8.3a3.7 3.7 0 0 1 0 7.4Z", true, false, 1.0f, 0f, false),
    )
    "I33" -> listOf(
        VeilStroke("M6 2.5V16q0 2 2 2h13.5M2.5 6H16q2 0 2 2v13.5", false, true, 1.0f, 0f, false),
        VeilStroke("M10 14l4-4m-3.2-.1h3.3v3.3", false, true, 1.0f, 0f, false),
    )
    "I34" -> listOf(
        VeilStroke("M4 16.6 2.4 11l16.8-4.8 1.7 5.6ZM8.1 9.8l.6 2m3.4-3.2.6 2M16 7.5l.6 2", false, true, 1.0f, 0f, false),
        VeilStroke("M3 20h18M8 4.1q3.2-2.7 7.2-1.1", false, true, 1.0f, 0f, false),
    )
    "I35" -> listOf(
        VeilStroke("M6.5 3.7h11l4 16.6h-19Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5 11.5h14M10 4.2 9 20m5-15.8L15 20", false, true, 1.0f, 0f, false),
    )
    "I36" -> listOf(
        VeilStroke("M13.6 7.1 4.5 16.2l-1.6 4.9 4.9-1.6 9.1-9.1M11.6 5l7.5 7.5", false, true, 1.0f, 0f, false),
        VeilStroke("M14.5 7.6l4.1-4.1c1.4-1.4 3.7.8 2.3 2.3l-4.1 4.1", false, true, 1.0f, 0f, false),
        VeilStroke("M6.8 14.2h6.1", false, true, 1.0f, 0f, false),
    )
    "I37" -> listOf(
        VeilStroke("M4 13.8 13.8 4a4.4 4.4 0 0 1 6.2 6.2L10.2 20A4.4 4.4 0 0 1 4 13.8Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.7 9.1l6.2 6.2M14.8 8.9l-6 6", false, true, 1.0f, 0f, false),
        VeilStroke("M5.94 17a0.86 0.86 0 1 0 1.72 0a0.86 0.86 0 1 0 -1.72 0ZM16.14 6.9a0.86 0.86 0 1 0 1.72 0a0.86 0.86 0 1 0 -1.72 0Z", true, false, 1.0f, 0f, false),
    )
    "I38" -> listOf(
        VeilStroke("M9 13.4c2-3.1-1-4.8-1-7a4 4 0 0 1 8 0c0 2.2-3 3.9-1 7H18q2 0 2 2V18H4v-2.6q0-2 2-2ZM8.5 13.4h7", false, true, 1.0f, 0f, false),
        VeilStroke("M4 21.2h16", false, true, 1.0f, 0f, false),
    )
    "I39" -> listOf(
        VeilStroke("M3.3 12.4 12 3.7q1.5-1.3 3 0l5.5 5.4q1.4 1.4-.1 2.9l-8.6 8.7h-4l-4.5-4.6q-1.5-1.8 0-3.7Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8.2 7.5l8.1 8.1M12 20.7h9.4", false, true, 1.0f, 0f, false),
    )
    "I40" -> listOf(
        VeilStroke("M3 9.4q0-1.5 1.6-1.5h9q2 0 2 2v9.2q0 2-2 2H4.7Q3 21.1 3 19ZM3.5 17.1l4.2-3.9 4.8 4.5", false, true, 1.0f, 0f, false),
        VeilStroke("M11 3H6M21 13.5v4.2", false, true, 1.0f, 0f, false),
        VeilStroke("M18.1 2.1q0 3.8 3.8 3.8q-3.8 0 -3.8 3.8q0 -3.8 -3.8 -3.8q3.8 0 3.8 -3.8Z", false, true, 1.0f, 0f, false),
    )
    "I41" -> listOf(
        VeilStroke("M2.7 4v16.6h19", false, true, 1.0f, 0f, false),
        VeilStroke("M5.3 17v-4M8.5 17V7M11.7 17V3.4M14.9 17V9.7M18.1 17v-5.2M21.3 17v-8", false, true, 1.0f, 0f, false),
    )
    "I42" -> listOf(
        VeilStroke("M5.8 3h12.4q2.8 0 2.8 2.8v12.4q0 2.8 -2.8 2.8h-12.4q-2.8 0 -2.8 -2.8v-12.4q0 -2.8 2.8 -2.8Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3.3 19c14-.1 3.7-13.8 17.5-13.8", false, true, 1.0f, 0f, false),
        VeilStroke("M7.3 17.1a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0ZM12.9 7.4a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0Z", true, false, 1.0f, 0f, false),
    )
    "I43" -> listOf(
        VeilStroke("M2.7 13.3h18.6M4.6 10.4l4.1-7.1 3.4 5.4 3.3-3.3 4.2 5", false, true, 1.0f, 0f, false),
        VeilStroke("M4.2 15.4 7 20.5H1.5ZM12 15.4l2.7 5.1H9.3Zm7.8 0 2.7 5.1H17Z", true, false, 1.0f, 0f, false),
    )
    "I44" -> listOf(
        VeilStroke("M5.7 3h12.6q2.7 0 2.7 2.7v12.6q0 2.7 -2.7 2.7h-12.6q-2.7 0 -2.7 -2.7v-12.6q0 -2.7 2.7 -2.7ZM4 20 20 4", false, true, 1.0f, 0f, false),
        VeilStroke("M5.75 8.2h5.1M8.3 5.65v5.1", false, true, 1.0f, 0f, false),
        VeilStroke("M13.3 16h5.1", false, true, 1.0f, 0f, false),
    )
    "I45" -> listOf(
        VeilStroke("M5.8 18.2a8.8 8.8 0 1 0 12.4-12.4 8.8 8.8 0 0 0-12.4 12.4Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.8 18.2 18.2 5.8", false, true, 1.0f, 0f, false),
        VeilStroke("M5.8 18.2A8.8 8.8 0 0 1 18.2 5.8Z", true, false, 0.18f, 0f, false),
        VeilStroke("M6.35 8a1.45 1.45 0 1 0 2.9 0a1.45 1.45 0 1 0 -2.9 0Z", true, false, 1.0f, 0f, false),
    )
    "I46" -> listOf(
        VeilStroke("M3.2 12a8.8 8.8 0 1 0 17.6 0a8.8 8.8 0 1 0 -17.6 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M5.7 18.2 18.2 5.7M9 20.2l11.2-11M14.3 20.1l5.8-5.8", false, true, 1.0f, 0f, false),
        VeilStroke("M5.7 18.2 18.2 5.7a8.8 8.8 0 0 1-12.5 12.5", true, false, 0.18f, 0f, false),
    )
    "I47" -> listOf(
        VeilStroke("M8.1 5.1a2.6 2.6 0 0 1 5.2 0v8.2a4.6 4.6 0 1 1-5.2 0ZM17 6h3.5M17 10h2.2", false, true, 1.0f, 0f, false),
        VeilStroke("M10.7 8.6v8.7", false, true, 1.0f, 0f, false),
        VeilStroke("M8.8 17.2a1.9 1.9 0 1 0 3.8 0a1.9 1.9 0 1 0 -3.8 0Z", true, false, 1.0f, 0f, false),
    )
    "I48" -> listOf(
        VeilStroke("M2.6 12a9.4 9.4 0 1 0 18.8 0a9.4 9.4 0 1 0 -18.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M12 3v9l7.8 4.6M12 12l-7.8 4.6M12 6.5a5.5 5.5 0 1 0 5.5 5.5", false, true, 1.0f, 0f, false),
    )
    "I49" -> listOf(
        VeilStroke("M4.2 4.5h4.2q1.7 0 1.7 1.7v11.6q0 1.7 -1.7 1.7h-4.2q-1.7 0 -1.7 -1.7v-11.6q0 -1.7 1.7 -1.7Z", false, true, 1.0f, 0f, false),
        VeilStroke("M15.6 4.5h4.2q1.7 0 1.7 1.7v11.6q0 1.7 -1.7 1.7h-4.2q-1.7 0 -1.7 -1.7v-11.6q0 -1.7 1.7 -1.7Z", false, true, 1.0f, 0f, false),
        VeilStroke("M3 15l3.8-4.7 3.1 3.1m4.2 2.4 3-3.8 4.1 4.2", false, true, 1.0f, 0f, false),
    )
    "I50" -> listOf(
        VeilStroke("M4.4 3.8h10.2q1.7 0 1.7 1.7v8.6q0 1.7 -1.7 1.7h-10.2q-1.7 0 -1.7 -1.7v-8.6q0 -1.7 1.7 -1.7Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9.4 8.2h10.2q1.7 0 1.7 1.7v8.6q0 1.7 -1.7 1.7h-10.2q-1.7 0 -1.7 -1.7v-8.6q0 -1.7 1.7 -1.7Z", false, true, 1.0f, 0f, false),
        VeilStroke("M9.4 8.2h10.2q1.7 0 1.7 1.7v8.6q0 1.7 -1.7 1.7h-10.2q-1.7 0 -1.7 -1.7v-8.6q0 -1.7 1.7 -1.7Z", true, false, 0.18f, 0f, false),
        VeilStroke("M8 12l3.8-3.8M9 15.5l6.8-6.8", false, true, 1.0f, 0f, false),
    )
    "I51" -> listOf(
        VeilStroke("M8 5H5q-2 0-2 2v10q0 2 2 2h3M16 5h3q2 0 2 2v10q0 2-2 2h-3", false, true, 1.0f, 0f, false),
        VeilStroke("M12 2.5v19M8 10 6 12l2 2m8-4 2 2-2 2", false, true, 1.0f, 0f, false),
    )
    "I52" -> listOf(
        VeilStroke("M2.7 13.2a5 5 0 1 0 10 0a5 5 0 1 0 -10 0ZM11.3 16.8 15.6 21", false, true, 1.0f, 0f, false),
        VeilStroke("M8 5V3h13v12h-3", false, true, 1.0f, 0f, false),
        VeilStroke("M14.8 6.4h3V9.5M17.8 6.4l-4.2 4.2", false, true, 1.0f, 0f, false),
    )
    "I53" -> listOf(
        VeilStroke("M3.2 9V3.9M3.2 9H8M3.3 8.8a9.2 9.2 0 1 1 .2 7.3", false, true, 1.0f, 0f, false),
        VeilStroke("M8.7 8.7h7.2q1.2 0 1.2 1.2v4.8q0 1.2 -1.2 1.2h-7.2q-1.2 0 -1.2 -1.2v-4.8q0 -1.2 1.2 -1.2Z", false, true, 1.0f, 0f, false),
        VeilStroke("M8 15l3.4-3.7 2.6 2.6 2-1.3", false, true, 1.0f, 0f, false),
    )
    "I54" -> listOf(
        VeilStroke("M3 20.5h18M5 16.7v-4.1M12 16.7v-2.1M19 16.7V9.2", false, true, 1.0f, 0f, false),
        VeilStroke("M10.3 2l1.6 3.2 3.5.4-2.6 2.5.7 3.5-3.2-1.7-3.1 1.7.6-3.5-2.5-2.5 3.5-.4Z", false, true, 1.0f, 0f, false),
    )
    "I55" -> listOf(
        VeilStroke("M3 8V5q0-2 2-2h3m8 0h3q2 0 2 2v3m0 8v3q0 2-2 2h-3m-8 0H5q-2 0-2-2v-3", false, true, 1.0f, 0f, false),
        VeilStroke("M6.8 15.9 12 7.5l5.2 8.4ZM12 10.9v1.4", false, true, 1.0f, 0f, false),
        VeilStroke("M11.42 14.2a0.58 0.58 0 1 0 1.16 0a0.58 0.58 0 1 0 -1.16 0Z", true, false, 1.0f, 0f, false),
    )
    "I56" -> listOf(
        VeilStroke("M12 21H5q-2 0-2-2V5q0-2 2-2h14q2 0 2 2v7M3.5 15l5.2-5.3 4.8 4.8", false, true, 1.0f, 0f, false),
        VeilStroke("M14.4 7.9a1.4 1.4 0 1 0 2.8 0a1.4 1.4 0 1 0 -2.8 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M13.6 18.6l2.7 2.5 5.3-6.5", false, true, 1.0f, 0f, false),
    )
    "I57" -> listOf(
        VeilStroke("M3 8.5V4m0 4.5h4.7M3.4 8.5a9.2 9.2 0 1 1-.2 6.8", false, true, 1.0f, 0f, false),
        VeilStroke("M12 7v5.2l4 2.4", false, true, 1.0f, 0f, false),
    )
    "I58" -> listOf(
        VeilStroke("M3.3 5H21M3.3 11.8H12M3.3 18.6H10", false, true, 1.0f, 0f, false),
        VeilStroke("M15 10.5l7 5.1-7 5Z", true, false, 1.0f, 0f, false),
    )
    "I59" -> listOf(
        VeilStroke("M5.8 3h12.4q2.8 0 2.8 2.8v12.4q0 2.8 -2.8 2.8h-12.4q-2.8 0 -2.8 -2.8v-12.4q0 -2.8 2.8 -2.8Z", false, true, 1.0f, 0f, false),
        VeilStroke("M11.2 8H16v4.8M16 8l-8 8M8 11.2V16h4.8", false, true, 1.0f, 0f, false),
    )
    "I60" -> listOf(
        VeilStroke("M2.5 14.8a5.6 5.6 0 1 0 11.2 0a5.6 5.6 0 1 0 -11.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M10.3 14.8a5.6 5.6 0 1 0 11.2 0a5.6 5.6 0 1 0 -11.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6.4 8.2a5.6 5.6 0 1 0 11.2 0a5.6 5.6 0 1 0 -11.2 0Z", false, true, 1.0f, 0f, false),
        VeilStroke("M6.4 8.2a5.6 5.6 0 1 0 11.2 0a5.6 5.6 0 1 0 -11.2 0Z", true, false, 0.18f, 0f, false),
    )
    "I61" -> listOf(
        VeilStroke("M14 21H6q-2 0-2-2V5q0-2 2-2h8l6 6v3M14 3v6h6M8 9h2M8 13h5M8 17h3", false, true, 1.0f, 0f, false),
        VeilStroke("M17.05 14.8a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0Z", true, false, 1.0f, 0f, false),
        VeilStroke("M18.3 18v3", false, true, 1.0f, 0f, false),
    )
    "I62" -> listOf(
        VeilStroke("M5 8h14q2 0 2 2v9q0 2-2 2H5q-2 0-2-2v-9q0-2 2-2M7 4h10", false, true, 1.0f, 0f, false),
        VeilStroke("M12 10.1c0 0-3.1 3.8-3.1 5.3a3.1 3.1 0 0 0 6.2 0c0-1.5-3.1-5.3-3.1-5.3Z", false, true, 1.0f, 0f, false),
    )
    "I63" -> listOf(
        VeilStroke("M3 9v10q0 2 2 2h11M13 16H9q-2 0-2-2V6q0-2 2-2h4M20 12v2q0 2-2 2", false, true, 1.0f, 0f, false),
        VeilStroke("M12 11l8.5-8.5M15 2.5h5.5V8", false, true, 1.0f, 0f, false),
    )
    "I64" -> listOf(
        VeilStroke("M3 7.2 12 2.6l9 4.6v9.6L12 21.4l-9-4.6ZM3 7.2l9 4.7 9-4.7M12 12v9.1", false, true, 1.0f, 0f, false),
        VeilStroke("M7.5 4.9 16.8 9.5v4.3l-1.5-.2-1.6 1.7V11L4.5 6.5", false, true, 1.0f, 0f, false),
    )
    else -> error("Unknown Veil icon $id")
}
