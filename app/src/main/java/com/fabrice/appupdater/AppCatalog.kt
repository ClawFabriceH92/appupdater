package com.fabrice.appupdater

/** Catalogue des apps gérées par AppUpdater. */
data class AppEntry(
    val packageName: String,
    val repo: String,
    val label: String,
)

object AppCatalog {
    val apps = listOf(
        AppEntry("com.trucdecomptable.ollamachat", "ClawFabriceH92/ollamachat", "OllamaChat"),
        AppEntry("com.fabrice.network.scanner", "ClawFabriceH92/network-scanner", "Network Scanner"),
        AppEntry("com.fabrice.spaceskysea", "ClawFabriceH92/spaceskysea-radar", "SpaceSkySea Radar"),
        AppEntry("com.trucdecomptable.cuissonvapeur", "ClawFabriceH92/cuisson-vapeur-legumes", "Cuisson vapeur"),
        AppEntry("com.trucdecomptable.lumen", "ClawFabriceH92/lumen-horloge", "Lumen"),
        AppEntry("com.fabrice.vigie", "ClawFabriceH92/vigie", "Vigie"),
        AppEntry("com.fabrice.monumentsnearby", "ClawFabriceH92/monuments-nearby", "Monuments Nearby"),
        AppEntry("com.fabrice.plansms", "ClawFabriceH92/plansms", "PlanSMS"),
    )
}
