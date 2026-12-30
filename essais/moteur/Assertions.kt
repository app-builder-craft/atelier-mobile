package atelier.mobile.moteur

fun assertion(cas: String, condition: Boolean, detail: String = "") {
    if (!condition) throw AssertionError("$cas : $detail")
}
