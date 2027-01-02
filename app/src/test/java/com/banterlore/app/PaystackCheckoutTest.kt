package com.banterlore.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the inline-checkout touch contract: PaystackPop's iframe is
 * appended to <body> outside the Radix dialog that opened it, so it
 * inherits the dialog's body pointer-events:none lock and its
 * payment-method taps fall through until Back closes the dialog. The
 * native unlock must re-enable pointer-events on Paystack's own frames
 * only, without touching the dialog lock for the rest of the page.
 */
class PaystackCheckoutTest {

    @Test
    fun touchUnlockReenablesPointerEventsOnPaystackFramesOnly() {
        val js = PaystackCheckout.TOUCH_UNLOCK_JS
        // Identifies the checkout iframe and its background loader iframe.
        assertTrue(js.contains("paystack-checkout-"))
        assertTrue(js.contains("://checkout.paystack.com/"))
        assertTrue(js.contains("app-loader"))
        // Re-enables taps on those frames, overriding the inherited lock.
        assertTrue(js.contains("setProperty('pointer-events','auto','important')"))
        // Never clears the lock on the page/dialog itself.
        assertFalse(js.contains("document.body.style"))
        assertFalse(js.contains("pointer-events','none'"))
    }

    @Test
    fun touchUnlockWatchesForFramesAndFocusesWhenVisible() {
        val js = PaystackCheckout.TOUCH_UNLOCK_JS
        // Frames are added/toggled after page load (setup + openIframe),
        // so a one-off scan is not enough.
        assertTrue(js.contains("MutationObserver"))
        assertTrue(js.contains("__blPaystackTouchUnlockInstalled"))
        // Focus once per open so card/M-Pesa input works immediately.
        assertTrue(js.contains("blPaystackFocused"))
        assertTrue(js.contains("f.focus"))
    }

    @Test
    fun paystackHostCheckIsExact() {
        assertTrue(PaystackCheckout.isPaystackHost("checkout.paystack.com"))
        assertTrue(PaystackCheckout.isPaystackHost("paystack.co"))
        assertTrue(PaystackCheckout.isPaystackHost("api.paystack.co"))
        assertFalse(PaystackCheckout.isPaystackHost("paystack.com.evil.example"))
        assertFalse(PaystackCheckout.isPaystackHost("banterlore.app"))
        assertFalse(PaystackCheckout.isPaystackHost(null))
    }
}
