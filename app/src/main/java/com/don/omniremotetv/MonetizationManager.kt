package com.don.omniremotetv

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar

class MonetizationManager(
    private val context: Context,
    private val telemetry: TelemetryLogger
) : PurchasesUpdatedListener {

    companion object {
        // Google Official Test Ad Unit IDs (Replace with your AdMob IDs before production release)
        const val BANNER_AD_UNIT_ID = "ca-app-pub-3940256099942544/6300978111"
        const val INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-3940256099942544/1033173712"
        const val REWARDED_AD_UNIT_ID = "ca-app-pub-3940256099942544/5224354917"

        // Google Play Console Product IDs
        const val PRODUCT_LIFETIME_PRO = "omniremote_lifetime_pro"
        const val PRODUCT_ANNUAL_PASS = "omniremote_annual_pass"

        private const val INTERSTITIAL_COOLDOWN_MS = 180_000L // 3 minutes
        private const val REWARD_DURATION_MS = 24 * 60 * 60 * 1000L // 24 hours
        const val MAX_MONTHLY_REWARD_UNLOCKS = 3
    }

    private val prefs = context.getSharedPreferences("omni_monetization_prefs", Context.MODE_PRIVATE)

    private val _isProUser = MutableStateFlow(prefs.getBoolean("is_lifetime_pro", false))
    val isProUser: StateFlow<Boolean> = _isProUser.asStateFlow()

    private val _rewardUnlockUntil = MutableStateFlow(prefs.getLong("reward_unlock_until", 0L))
    val rewardUnlockUntil: StateFlow<Long> = _rewardUnlockUntil.asStateFlow()

    private val _lifetimePrice = MutableStateFlow("$5.99")
    val lifetimePrice: StateFlow<String> = _lifetimePrice.asStateFlow()

    private val _annualPrice = MutableStateFlow("$2.99 / yr")
    val annualPrice: StateFlow<String> = _annualPrice.asStateFlow()

    private var interstitialAd: InterstitialAd? = null
    private var rewardedAd: RewardedAd? = null
    private var lastInterstitialShownTime = 0L
    private var interstitialShownThisSession = false

    private var lifetimeProductDetails: ProductDetails? = null
    private var annualProductDetails: ProductDetails? = null

    private val billingClient: BillingClient = BillingClient.newBuilder(context)
        .setListener(this)
        .enablePendingPurchases()
        .build()

    fun initialize() {
        MobileAds.initialize(context) {
            if (!_isProUser.value) {
                loadInterstitialAd()
                loadRewardedAd()
            }
        }
        connectBilling()
    }

    fun hasProAccess(): Boolean {
        if (_isProUser.value) return true
        return System.currentTimeMillis() < _rewardUnlockUntil.value
    }

    fun isFirstPairingCompleted(): Boolean {
        return prefs.getBoolean("first_pairing_done", false)
    }

    fun markFirstPairingCompleted() {
        prefs.edit().putBoolean("first_pairing_done", true).apply()
    }

    fun getRemainingMonthlyUnlocks(): Int {
        val currentMonth = Calendar.getInstance().get(Calendar.YEAR) * 100 + Calendar.getInstance().get(Calendar.MONTH)
        val savedMonth = prefs.getInt("reward_month_key", -1)
        val usedCount = if (savedMonth == currentMonth) prefs.getInt("reward_used_count", 0) else 0
        return (MAX_MONTHLY_REWARD_UNLOCKS - usedCount).coerceAtLeast(0)
    }

    private fun incrementMonthlyUnlockCount() {
        val currentMonth = Calendar.getInstance().get(Calendar.YEAR) * 100 + Calendar.getInstance().get(Calendar.MONTH)
        val savedMonth = prefs.getInt("reward_month_key", -1)
        val prevCount = if (savedMonth == currentMonth) prefs.getInt("reward_used_count", 0) else 0
        prefs.edit()
            .putInt("reward_month_key", currentMonth)
            .putInt("reward_used_count", prevCount + 1)
            .apply()
    }

    private fun loadInterstitialAd() {
        if (_isProUser.value) return
        val adRequest = AdRequest.Builder().build()
        InterstitialAd.load(
            context,
            INTERSTITIAL_AD_UNIT_ID,
            adRequest,
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    interstitialAd = ad
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    interstitialAd = null
                }
            }
        )
    }

    fun maybeShowSessionConnectInterstitial(activity: Activity) {
        if (_isProUser.value) return
        if (!isFirstPairingCompleted()) return
        if (interstitialShownThisSession) return

        val now = System.currentTimeMillis()
        if (now - lastInterstitialShownTime < INTERSTITIAL_COOLDOWN_MS) return

        val ad = interstitialAd ?: return
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                interstitialAd = null
                loadInterstitialAd()
            }
        }
        interstitialShownThisSession = true
        lastInterstitialShownTime = now
        telemetry.logEvent("interstitial_shown")
        ad.show(activity)
    }

    private fun loadRewardedAd() {
        if (_isProUser.value) return
        val adRequest = AdRequest.Builder().build()
        RewardedAd.load(
            context,
            REWARDED_AD_UNIT_ID,
            adRequest,
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewardedAd = ad
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    rewardedAd = null
                }
            }
        )
    }

    fun showRewardedUnlock(
        activity: Activity,
        onUnlocked: () -> Unit,
        onUnavailable: (String) -> Unit
    ) {
        if (getRemainingMonthlyUnlocks() <= 0) {
            onUnavailable("Monthly free trial limit (3/3) reached. Upgrade to Lifetime Pro!")
            return
        }

        val ad = rewardedAd
        if (ad != null) {
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    rewardedAd = null
                    loadRewardedAd()
                }
            }
            ad.show(activity) {
                incrementMonthlyUnlockCount()
                grant24HourRewardAccess()
                telemetry.logEvent("rewarded_unlock_granted")
                onUnlocked()
            }
        } else {
            loadRewardedAd()
            onUnavailable("Video ad is still loading. Please tap again in 3 seconds.")
        }
    }

    private fun grant24HourRewardAccess() {
        val until = System.currentTimeMillis() + REWARD_DURATION_MS
        prefs.edit().putLong("reward_unlock_until", until).apply()
        _rewardUnlockUntil.value = until
    }

    private fun connectBilling() {
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryProducts()
                    restorePurchases()
                }
            }
            override fun onBillingServiceDisconnected() {}
        })
    }

    private fun queryProducts() {
        val inappParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_LIFETIME_PRO)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                )
            ).build()

        billingClient.queryProductDetailsAsync(inappParams) { result, list ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK && list.isNotEmpty()) {
                lifetimeProductDetails = list[0]
                list[0].oneTimePurchaseOfferDetails?.formattedPrice?.let {
                    _lifetimePrice.value = it
                }
            }
        }

        val subsParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_ANNUAL_PASS)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
            ).build()

        billingClient.queryProductDetailsAsync(subsParams) { result, list ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK && list.isNotEmpty()) {
                annualProductDetails = list[0]
                val offer = list[0].subscriptionOfferDetails?.firstOrNull()
                val price = offer?.pricingPhases?.pricingPhaseList?.firstOrNull()?.formattedPrice
                if (price != null) {
                    _annualPrice.value = "$price / yr"
                }
            }
        }
    }

    fun launchLifetimePurchase(activity: Activity): Boolean {
        val details = lifetimeProductDetails ?: return false
        telemetry.logEvent("purchase_initiated", mapOf("sku" to PRODUCT_LIFETIME_PRO))
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build()
                )
            ).build()
        billingClient.launchBillingFlow(activity, params)
        return true
    }

    fun launchAnnualPurchase(activity: Activity): Boolean {
        val details = annualProductDetails ?: return false
        val offerToken = details.subscriptionOfferDetails?.firstOrNull()?.offerToken ?: return false
        telemetry.logEvent("purchase_initiated", mapOf("sku" to PRODUCT_ANNUAL_PASS))
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .setOfferToken(offerToken)
                        .build()
                )
            ).build()
        billingClient.launchBillingFlow(activity, params)
        return true
    }

    fun restorePurchases() {
        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { _, purchases ->
            handlePurchases(purchases)
        }
        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        ) { _, purchases ->
            handlePurchases(purchases)
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            handlePurchases(purchases)
        }
    }

    private fun handlePurchases(purchases: List<Purchase>) {
        for (purchase in purchases) {
            if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) {
                if (!purchase.isAcknowledged) {
                    val ackParams = AcknowledgePurchaseParams.newBuilder()
                        .setPurchaseToken(purchase.purchaseToken)
                        .build()
                    billingClient.acknowledgePurchase(ackParams) {}
                }
                prefs.edit().putBoolean("is_lifetime_pro", true).apply()
                _isProUser.value = true
                telemetry.logEvent("purchase_complete")
            }
        }
    }
}
