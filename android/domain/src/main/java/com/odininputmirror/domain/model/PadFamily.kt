package com.odininputmirror.domain.model

/** Whose layout a controller is printed in, so the app draws it and names its buttons the way it looks. */
enum class PadFamily {
    XBOX,
    PLAYSTATION,
    NINTENDO,
    ;

    companion object {
        /**
         * From SDL's name for the pad type ([driver], null when SDL does not read it) and its
         * `vvvv:pppp`. Follows the mode the pad is in, not its brand: a pad switched to PS4 mode reports
         * itself as one. Anything unknown is drawn as an Xbox pad.
         */
        fun of(driver: String?, vendorProduct: String?): PadFamily = when {
            driver == null -> ofVendor(vendorProduct)
            driver.startsWith("ps") -> PLAYSTATION
            driver.startsWith("switch") || driver.startsWith("joycon") || driver.startsWith("nintendo") -> NINTENDO
            driver.startsWith("xbox") -> XBOX
            else -> ofVendor(vendorProduct)
        }

        private fun ofVendor(vendorProduct: String?): PadFamily =
            when (vendorProduct?.substringBefore(':')?.lowercase()) {
                "054c" -> PLAYSTATION
                "057e" -> NINTENDO
                else -> XBOX
            }
    }
}

enum class PadConnection { USB, BLUETOOTH }
