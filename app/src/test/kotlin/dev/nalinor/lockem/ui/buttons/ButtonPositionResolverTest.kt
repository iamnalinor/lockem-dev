package dev.nalinor.lockem.ui.buttons

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ButtonPositionResolverTest {
    private val resolver = ButtonPositionResolver()

    @Test
    fun pixel9aByModelReturnsMeasuredHardwareCoordinates() {
        val device =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 9a",
                device = "tegu",
                screenHeightPx = 2424,
            )

        val result = resolver.resolve(device)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(ButtonPosition(730, ButtonSide.RIGHT), anchored.power)
        assertEquals(ButtonPosition(1038, ButtonSide.RIGHT), anchored.volumeUp)
        assertEquals(ButtonPosition(1204, ButtonSide.RIGHT), anchored.volumeDown)
        assertEquals(LayoutConfidence.EXACT, anchored.confidence)
        assertEquals(ButtonLayoutSource.MODEL_TABLE, anchored.source)
    }

    @Test
    fun pixel9aMatchesByCodenameEvenWithDifferentModelString() {
        val device =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 9a (Custom ROM)",
                device = "tegu",
                screenHeightPx = 2424,
            )

        val result = resolver.resolve(device)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(730, anchored.power.yPx)
        assertEquals(1038, anchored.volumeUp.yPx)
        assertEquals(1204, anchored.volumeDown.yPx)
        assertEquals(ButtonLayoutSource.MODEL_TABLE, anchored.source)
    }

    @Test
    fun verifiedTableEntriesAlwaysIncludeVerifiableSources() {
        assertTrue(DefaultButtonCatalog.verifiedModels.isNotEmpty())
        DefaultButtonCatalog.verifiedModels.forEach { entry ->
            assertTrue(entry.source.isNotBlank(), "Missing source for ${entry.identity}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            VerifiedButtonModel(
                identity = ModelIdentity("Google", "pixel-9", setOf("Pixel 9a")),
                coordinates = ButtonCoordinates(730, 1038, 1204, 2424),
                sides = ButtonSides(ButtonSide.RIGHT, ButtonSide.RIGHT),
                source = "   ",
            )
        }
    }

    @Test
    fun tier1ScalesMeasuredCoordinatesWhenScreenHeightDiffers() {
        val device =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 9a",
                device = "tegu",
                screenHeightPx = 1212,
            )

        val result = resolver.resolve(device)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(365, anchored.power.yPx)
        assertEquals(519, anchored.volumeUp.yPx)
        assertEquals(602, anchored.volumeDown.yPx)
        assertEquals(LayoutConfidence.EXACT, anchored.confidence)
        assertEquals(ButtonLayoutSource.MODEL_TABLE, anchored.source)
    }

    @Test
    fun tier1TakesPrecedenceOverSystemResources() {
        val device =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 9a",
                device = "tegu",
                screenHeightPx = 2424,
            )
        val system =
            SystemButtonReadings(
                powerYPx = 800,
                volumeUpYPx = 1100,
                volumeDownYPx = 1300,
            )

        val result = resolver.resolve(device, system)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(730, anchored.power.yPx)
        assertEquals(1038, anchored.volumeUp.yPx)
        assertEquals(1204, anchored.volumeDown.yPx)
        assertEquals(ButtonLayoutSource.MODEL_TABLE, anchored.source)
    }

    @Test
    fun tier2UsesAllThreeExactSystemCoordinatesWhenNotInTable() {
        val device =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 10 Pro",
                device = "mustang",
                screenHeightPx = 2856,
            )
        val system =
            SystemButtonReadings(
                powerYPx = 860,
                volumeUpYPx = 1220,
                volumeDownYPx = 1410,
            )

        val result = resolver.resolve(device, system)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(ButtonPosition(860, ButtonSide.RIGHT), anchored.power)
        assertEquals(ButtonPosition(1220, ButtonSide.RIGHT), anchored.volumeUp)
        assertEquals(ButtonPosition(1410, ButtonSide.RIGHT), anchored.volumeDown)
        assertEquals(LayoutConfidence.EXACT, anchored.confidence)
        assertEquals(ButtonLayoutSource.SYSTEM_RESOURCES, anchored.source)
    }

    @Test
    fun tier2DiscardsSentinelZeroAnd620Values() {
        val unknownDevice =
            DeviceInfo(
                manufacturer = "Acme",
                brand = "acme",
                model = "Mystery One",
                device = "mystery",
                screenHeightPx = 2400,
            )

        val withZeroPower =
            resolver.resolve(
                unknownDevice,
                SystemButtonReadings(powerYPx = 0, volumeUpYPx = 1000, volumeDownYPx = 1200),
            )
        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), withZeroPower)

        val withDefault620Power =
            resolver.resolve(
                unknownDevice,
                SystemButtonReadings(powerYPx = 620, volumeUpYPx = 1000, volumeDownYPx = 1200),
            )
        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), withDefault620Power)

        val withZeroVolume =
            resolver.resolve(
                unknownDevice,
                SystemButtonReadings(powerYPx = 800, volumeUpYPx = 0, volumeDownYPx = 1200),
            )
        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), withZeroVolume)

        val with620Volume =
            resolver.resolve(
                unknownDevice,
                SystemButtonReadings(powerYPx = 800, volumeUpYPx = 620, volumeDownYPx = 1200),
            )
        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), with620Volume)
    }

    @Test
    fun sentinel620PowerIsNotUsedAsAnchorInTier3() {
        val samsung =
            DeviceInfo(
                manufacturer = "samsung",
                brand = "samsung",
                model = "SM-S921B",
                device = "e1s",
                screenHeightPx = 2340,
            )

        val withoutSystem = resolver.resolve(samsung)
        val withSentinel620 = resolver.resolve(samsung, SystemButtonReadings(powerYPx = 620))

        assertEquals(withoutSystem, withSentinel620)
        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, withSentinel620)
        assertTrue(anchored.power.yPx != 620)
    }

    @Test
    fun negativeAndOutOfBoundsSystemValuesAreDiscarded() {
        val unknownDevice =
            DeviceInfo(
                manufacturer = "Acme",
                brand = "acme",
                model = "Mystery Two",
                device = "mystery2",
                screenHeightPx = 2400,
            )

        val negativePower =
            resolver.resolve(
                unknownDevice,
                SystemButtonReadings(powerYPx = -50, volumeUpYPx = 1000, volumeDownYPx = 1200),
            )
        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), negativePower)

        val beyondHeight =
            resolver.resolve(
                unknownDevice,
                SystemButtonReadings(powerYPx = 2400, volumeUpYPx = 1000, volumeDownYPx = 1200),
            )
        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), beyondHeight)

        val invertedVolume =
            resolver.resolve(
                unknownDevice,
                SystemButtonReadings(powerYPx = 700, volumeUpYPx = 1300, volumeDownYPx = 1100),
            )
        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), invertedVolume)
    }

    @Test
    fun tier3SiblingModelResolvesPixel9FromPixel9aScaledAndAnchoredToPower() {
        val pixel9ProXl =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 9 Pro XL",
                device = "komodo",
                screenHeightPx = 2992,
            )

        val unanchored = resolver.resolve(pixel9ProXl)
        val unanchoredResult = assertInstanceOf(ButtonLayout.Anchored::class.java, unanchored)
        assertEquals(LayoutConfidence.APPROXIMATE, unanchoredResult.confidence)
        assertEquals(ButtonLayoutSource.SIBLING_MODEL, unanchoredResult.source)
        assertEquals(ButtonSide.RIGHT, unanchoredResult.power.side)
        assertEquals(ButtonSide.RIGHT, unanchoredResult.volumeUp.side)
        assertTrue(unanchoredResult.power.yPx < unanchoredResult.volumeUp.yPx)
        assertTrue(unanchoredResult.volumeUp.yPx < unanchoredResult.volumeDown.yPx)
        // Pixel 9a (730/2424 * 2992 = 901), (1038/2424 * 2992 = 1281), (1204/2424 * 2992 = 1486)
        assertEquals(901, unanchoredResult.power.yPx)
        assertEquals(1281, unanchoredResult.volumeUp.yPx)
        assertEquals(1486, unanchoredResult.volumeDown.yPx)

        val anchored = resolver.resolve(pixel9ProXl, SystemButtonReadings(powerYPx = 950))
        val anchoredResult = assertInstanceOf(ButtonLayout.Anchored::class.java, anchored)
        assertEquals(LayoutConfidence.APPROXIMATE, anchoredResult.confidence)
        assertEquals(ButtonLayoutSource.SIBLING_MODEL, anchoredResult.source)
        assertEquals(950, anchoredResult.power.yPx)
        // Scaled sibling deltas from Pixel 9a: +(308/2424 * 2992 = 380), +(474/2424 * 2992 = 585)
        assertEquals(1330, anchoredResult.volumeUp.yPx)
        assertEquals(1535, anchoredResult.volumeDown.yPx)
    }

    @Test
    fun tier3ManufacturerLayoutResolvesSamsungWithPowerAnchor() {
        val galaxyS24 =
            DeviceInfo(
                manufacturer = "samsung",
                brand = "samsung",
                model = "SM-S921B",
                device = "e1s",
                screenHeightPx = 2340,
            )

        val result = resolver.resolve(galaxyS24, SystemButtonReadings(powerYPx = 1200))

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(LayoutConfidence.APPROXIMATE, anchored.confidence)
        assertEquals(ButtonLayoutSource.MANUFACTURER_LAYOUT, anchored.source)
        assertEquals(ButtonPosition(1200, ButtonSide.RIGHT), anchored.power)
        assertEquals(ButtonSide.RIGHT, anchored.volumeUp.side)
        assertEquals(ButtonSide.RIGHT, anchored.volumeDown.side)
        // Samsung has volume rocker ABOVE power button.
        assertTrue(anchored.volumeUp.yPx < anchored.volumeDown.yPx)
        assertTrue(anchored.volumeDown.yPx < anchored.power.yPx)
    }

    @Test
    fun tier3ManufacturerLayoutResolvesPixelWithoutSiblingAsPowerAboveVolume() {
        val pixel7 =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 7",
                device = "panther",
                screenHeightPx = 2400,
            )

        val result = resolver.resolve(pixel7)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(LayoutConfidence.APPROXIMATE, anchored.confidence)
        assertEquals(ButtonLayoutSource.MANUFACTURER_LAYOUT, anchored.source)
        assertEquals(ButtonSide.RIGHT, anchored.power.side)
        assertTrue(anchored.power.yPx < anchored.volumeUp.yPx)
        assertTrue(anchored.volumeUp.yPx < anchored.volumeDown.yPx)
    }

    @Test
    fun supportsAllLeftButtonsOnSamsungGalaxyNote10() {
        val note10 =
            DeviceInfo(
                manufacturer = "samsung",
                brand = "samsung",
                model = "SM-N975F",
                device = "d2s",
                screenHeightPx = 3040,
            )

        val result = resolver.resolve(note10)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(ButtonSide.LEFT, anchored.power.side)
        assertEquals(ButtonSide.LEFT, anchored.volumeUp.side)
        assertEquals(ButtonSide.LEFT, anchored.volumeDown.side)
        assertTrue(anchored.volumeUp.yPx < anchored.volumeDown.yPx)
        assertTrue(anchored.volumeDown.yPx < anchored.power.yPx)
    }

    @Test
    fun supportsSplitLeftVolumeAndRightPowerOnNothingPhone2() {
        val nothingPhone2 =
            DeviceInfo(
                manufacturer = "Nothing",
                brand = "Nothing",
                model = "A065",
                device = "Pong",
                screenHeightPx = 2412,
            )

        val result = resolver.resolve(nothingPhone2, SystemButtonReadings(powerYPx = 1120))

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(ButtonPosition(1120, ButtonSide.RIGHT), anchored.power)
        assertEquals(ButtonSide.LEFT, anchored.volumeUp.side)
        assertEquals(ButtonSide.LEFT, anchored.volumeDown.side)
        assertTrue(anchored.volumeUp.yPx < anchored.volumeDown.yPx)
    }

    @Test
    fun supportsLeftSideModelInTier1CustomCatalog() {
        val leftModel =
            VerifiedButtonModel(
                identity =
                    ModelIdentity(
                        manufacturer = "leftcorp",
                        series = "left-1",
                        models = setOf("LeftPhone 1"),
                        devices = setOf("left1"),
                    ),
                coordinates =
                    ButtonCoordinates(
                        powerYPx = 1100,
                        volumeUpYPx = 700,
                        volumeDownYPx = 900,
                        screenHeightPx = 2400,
                    ),
                sides = ButtonSides(power = ButtonSide.LEFT, volume = ButtonSide.LEFT),
                source = "Unit test fixture for left-side hardware",
            )
        val customResolver =
            ButtonPositionResolver(
                catalog =
                    object : ButtonCatalog by DefaultButtonCatalog {
                        override val verifiedModels: List<VerifiedButtonModel> = listOf(leftModel)

                        override fun findExactModel(deviceInfo: DeviceInfo): VerifiedButtonModel? =
                            if (deviceInfo.model == "LeftPhone 1") leftModel else null

                        override fun findSiblingModel(deviceInfo: DeviceInfo): VerifiedButtonModel? =
                            if (deviceInfo.model.startsWith("LeftPhone 1")) leftModel else null
                    },
            )

        val exact =
            customResolver.resolve(
                DeviceInfo("LeftCorp", "leftcorp", "LeftPhone 1", "left1", 2400),
            )
        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, exact)
        assertEquals(ButtonPosition(1100, ButtonSide.LEFT), anchored.power)
        assertEquals(ButtonPosition(700, ButtonSide.LEFT), anchored.volumeUp)
        assertEquals(ButtonPosition(900, ButtonSide.LEFT), anchored.volumeDown)
        assertEquals(LayoutConfidence.EXACT, anchored.confidence)
        assertEquals(ButtonLayoutSource.MODEL_TABLE, anchored.source)
    }

    @Test
    fun systemAudioPanelOnLeftSideFlagPlacesVolumeOnLeftInTier2() {
        val device =
            DeviceInfo(
                manufacturer = "CustomOEM",
                brand = "custom",
                model = "LeftVol 1",
                device = "leftvol",
                screenHeightPx = 2400,
            )
        val system =
            SystemButtonReadings(
                powerYPx = 1100,
                volumeUpYPx = 750,
                volumeDownYPx = 920,
                volumeOnLeftSide = true,
            )

        val result = resolver.resolve(device, system)

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(ButtonPosition(1100, ButtonSide.RIGHT), anchored.power)
        assertEquals(ButtonPosition(750, ButtonSide.LEFT), anchored.volumeUp)
        assertEquals(ButtonPosition(920, ButtonSide.LEFT), anchored.volumeDown)
        assertEquals(LayoutConfidence.EXACT, anchored.confidence)
        assertEquals(ButtonLayoutSource.SYSTEM_RESOURCES, anchored.source)
    }

    @Test
    fun unknownPhoneReturnsNeutralEvenWhenOnlyPowerIsKnown() {
        val unknown =
            DeviceInfo(
                manufacturer = "NoName",
                brand = "noname",
                model = "Phone Z",
                device = "phonez",
                screenHeightPx = 2400,
            )

        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), resolver.resolve(unknown))
        assertEquals(
            ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE),
            resolver.resolve(unknown, SystemButtonReadings(powerYPx = 950)),
        )
    }

    @Test
    fun androidEmulatorWithGoogleManufacturerReturnsNeutralNotPixel() {
        val emulator =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "sdk_gphone64_x86_64",
                device = "emu64xa",
                screenHeightPx = 2400,
            )

        assertEquals(ButtonLayout.Neutral(NeutralReason.UNKNOWN_DEVICE), resolver.resolve(emulator))
    }

    @Test
    fun ambiguousOemWhereOrderOrSideVariesReturnsNeutral() {
        val unknownOnePlus =
            DeviceInfo(
                manufacturer = "OnePlus",
                brand = "OnePlus",
                model = "OnePlus Future X",
                device = "opfuture",
                screenHeightPx = 2400,
            )
        assertEquals(
            ButtonLayout.Neutral(NeutralReason.AMBIGUOUS_ORDER_OR_SIDE),
            resolver.resolve(unknownOnePlus),
        )

        val unknownNothing =
            DeviceInfo(
                manufacturer = "Nothing",
                brand = "Nothing",
                model = "Phone (99)",
                device = "futurenothing",
                screenHeightPx = 2400,
            )
        assertEquals(
            ButtonLayout.Neutral(NeutralReason.AMBIGUOUS_ORDER_OR_SIDE),
            resolver.resolve(unknownNothing),
        )
    }

    @Test
    fun inconsistentSystemAnchorThatCannotPreserveOrderReturnsNeutral() {
        val galaxyS24 =
            DeviceInfo(
                manufacturer = "samsung",
                brand = "samsung",
                model = "SM-S921B",
                device = "e1s",
                screenHeightPx = 2340,
            )
        // Power at y=2 leaves no room above it for volume up and volume down on a Volume-above-Power phone.
        val result = resolver.resolve(galaxyS24, SystemButtonReadings(powerYPx = 2))

        assertEquals(ButtonLayout.Neutral(NeutralReason.INCONSISTENT_SYSTEM_VALUES), result)
    }

    @Test
    fun invalidScreenHeightReturnsNeutral() {
        val pixel9a =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 9a",
                device = "tegu",
                screenHeightPx = 0,
            )

        assertEquals(ButtonLayout.Neutral(NeutralReason.INVALID_SCREEN_HEIGHT), resolver.resolve(pixel9a))
    }

    @Test
    fun tier3ManufacturerLayoutSupportsXiaomiMotorolaAndSony() {
        val devices =
            listOf(
                DeviceInfo("Xiaomi", "Xiaomi", "24031PN0DC", "aurora", 3200),
                DeviceInfo("motorola", "motorola", "motorola edge 50 pro", "eqs", 2712),
                DeviceInfo("Sony", "Sony", "XQ-EC54", "pdx245", 2340),
            )
        devices.forEach { device ->
            val result = resolver.resolve(device)
            val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
            assertEquals(LayoutConfidence.APPROXIMATE, anchored.confidence)
            assertEquals(ButtonLayoutSource.MANUFACTURER_LAYOUT, anchored.source)
            assertEquals(ButtonSide.RIGHT, anchored.power.side)
            assertEquals(ButtonSide.RIGHT, anchored.volumeUp.side)
            assertTrue(anchored.volumeUp.yPx < anchored.volumeDown.yPx)
            assertTrue(anchored.volumeDown.yPx < anchored.power.yPx)
        }
    }

    @Test
    fun seriesOverridesHandleSamsungS10OnePlus10OnePlus12AndNothing3a() {
        val s10 = resolver.resolve(DeviceInfo("samsung", "samsung", "SM-G973F", "beyond1", 3040))
        val s10Anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, s10)
        assertEquals(ButtonSide.RIGHT, s10Anchored.power.side)
        assertEquals(ButtonSide.LEFT, s10Anchored.volumeUp.side)

        val onePlus10 = resolver.resolve(DeviceInfo("OnePlus", "OnePlus", "OnePlus 10 Pro", "OP515BL1", 3216))
        val op10Anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, onePlus10)
        assertEquals(ButtonSide.RIGHT, op10Anchored.power.side)
        assertEquals(ButtonSide.LEFT, op10Anchored.volumeUp.side)

        val onePlus12 = resolver.resolve(DeviceInfo("OnePlus", "OnePlus", "OnePlus 12", "OP5929L1", 3168))
        val op12Anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, onePlus12)
        assertEquals(ButtonSide.RIGHT, op12Anchored.power.side)
        assertEquals(ButtonSide.RIGHT, op12Anchored.volumeUp.side)
        assertTrue(op12Anchored.volumeDown.yPx < op12Anchored.power.yPx)

        val nothing3a = resolver.resolve(DeviceInfo("Nothing", "Nothing", "Phone (3a)", "Asteroids", 2392))
        val n3aAnchored = assertInstanceOf(ButtonLayout.Anchored::class.java, nothing3a)
        assertEquals(ButtonLayoutSource.MANUFACTURER_LAYOUT, n3aAnchored.source)
        assertEquals(ButtonSide.RIGHT, n3aAnchored.power.side)
        assertEquals(ButtonSide.LEFT, n3aAnchored.volumeUp.side)
        assertEquals(ButtonSide.LEFT, n3aAnchored.volumeDown.side)
        assertTrue(n3aAnchored.volumeUp.yPx < n3aAnchored.volumeDown.yPx)

        val nothing3aPro = resolver.resolve(DeviceInfo("Nothing", "Nothing", "A059", "asteroids", 2392))
        val n3aProAnchored = assertInstanceOf(ButtonLayout.Anchored::class.java, nothing3aPro)
        assertEquals(ButtonLayoutSource.MANUFACTURER_LAYOUT, n3aProAnchored.source)
        assertEquals(ButtonSide.RIGHT, n3aProAnchored.power.side)
        assertEquals(ButtonSide.LEFT, n3aProAnchored.volumeUp.side)
        assertEquals(ButtonSide.LEFT, n3aProAnchored.volumeDown.side)
    }

    @Test
    fun contradictoryPartialSystemPowerAndVolumeReturnsNeutral() {
        val pixel7 =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 7",
                device = "panther",
                screenHeightPx = 2400,
            )
        // Pixel has power ABOVE volume; partial system power below volumeUp contradicts that order.
        val result = resolver.resolve(pixel7, SystemButtonReadings(powerYPx = 1400, volumeUpYPx = 900))

        assertEquals(ButtonLayout.Neutral(NeutralReason.INCONSISTENT_SYSTEM_VALUES), result)
    }

    @Test
    fun powerAtBottomEdgeOfPowerAboveVolumePhoneReturnsNeutral() {
        val pixel7 =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 7",
                device = "panther",
                screenHeightPx = 2400,
            )
        val result = resolver.resolve(pixel7, SystemButtonReadings(powerYPx = 2398))

        assertEquals(ButtonLayout.Neutral(NeutralReason.INCONSISTENT_SYSTEM_VALUES), result)
    }

    @Test
    fun partialSystemVolumeReadingsAnchorPowerInTier3() {
        val pixel7 =
            DeviceInfo(
                manufacturer = "Google",
                brand = "google",
                model = "Pixel 7",
                device = "panther",
                screenHeightPx = 2400,
            )
        val result = resolver.resolve(pixel7, SystemButtonReadings(volumeUpYPx = 1050, volumeDownYPx = 1220))

        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, result)
        assertEquals(LayoutConfidence.APPROXIMATE, anchored.confidence)
        assertEquals(ButtonLayoutSource.MANUFACTURER_LAYOUT, anchored.source)
        assertEquals(1050, anchored.volumeUp.yPx)
        assertEquals(1220, anchored.volumeDown.yPx)
        assertTrue(anchored.power.yPx < anchored.volumeUp.yPx)
    }

    @Test
    fun knownManufacturerProfilesIncludeVerifiableSourceUrls() {
        val sampleDevices =
            listOf(
                DeviceInfo("Google", "google", "Pixel 7", "panther", 2400),
                DeviceInfo("samsung", "samsung", "SM-S921B", "e1s", 2340),
                DeviceInfo("samsung", "samsung", "SM-N975F", "d2s", 3040),
                DeviceInfo("samsung", "samsung", "SM-G973F", "beyond1", 3040),
                DeviceInfo("Nothing", "Nothing", "A065", "Pong", 2412),
                DeviceInfo("Nothing", "Nothing", "Phone (3a)", "Asteroids", 2392),
                DeviceInfo("OnePlus", "OnePlus", "OnePlus 10 Pro", "OP515BL1", 3216),
                DeviceInfo("OnePlus", "OnePlus", "OnePlus 12", "OP5929L1", 3168),
                DeviceInfo("Xiaomi", "Xiaomi", "24031PN0DC", "aurora", 3200),
                DeviceInfo("motorola", "motorola", "motorola edge 50 pro", "eqs", 2712),
                DeviceInfo("Sony", "Sony", "XQ-EC54", "pdx245", 2340),
            )
        sampleDevices.forEach { device ->
            val rule = DefaultButtonCatalog.resolveManufacturerRule(device)
            val known = assertInstanceOf(ManufacturerRule.Known::class.java, rule)
            assertTrue(
                known.profile.source.contains("https://"),
                "Expected verifiable URL in source for ${device.model}, got: ${known.profile.source}",
            )
        }
    }

    @Test
    fun audioPanelPreferenceDoesNotOverrideKnownHardwareSide() {
        val nothingPhone2 = DeviceInfo("Nothing", "Nothing", "A065", "Pong", 2412)
        val tier3Split = resolver.resolve(nothingPhone2, SystemButtonReadings(volumeOnLeftSide = false))
        val splitAnchored = assertInstanceOf(ButtonLayout.Anchored::class.java, tier3Split)
        assertEquals(ButtonSide.RIGHT, splitAnchored.power.side)
        assertEquals(ButtonSide.LEFT, splitAnchored.volumeUp.side)
        assertEquals(ButtonSide.LEFT, splitAnchored.volumeDown.side)

        val tier2Split =
            resolver.resolve(
                nothingPhone2,
                SystemButtonReadings(
                    powerYPx = 1100,
                    volumeUpYPx = 760,
                    volumeDownYPx = 940,
                    volumeOnLeftSide = false,
                ),
            )
        val tier2Anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, tier2Split)
        assertEquals(ButtonLayoutSource.SYSTEM_RESOURCES, tier2Anchored.source)
        assertEquals(ButtonSide.RIGHT, tier2Anchored.power.side)
        assertEquals(ButtonSide.LEFT, tier2Anchored.volumeUp.side)
        assertEquals(ButtonSide.LEFT, tier2Anchored.volumeDown.side)

        val galaxyS24 = DeviceInfo("samsung", "samsung", "SM-S921B", "e1s", 2340)
        val tier3Right = resolver.resolve(galaxyS24, SystemButtonReadings(volumeOnLeftSide = true))
        val rightAnchored = assertInstanceOf(ButtonLayout.Anchored::class.java, tier3Right)
        assertEquals(ButtonSide.RIGHT, rightAnchored.power.side)
        assertEquals(ButtonSide.RIGHT, rightAnchored.volumeUp.side)
        assertEquals(ButtonSide.RIGHT, rightAnchored.volumeDown.side)
    }

    @Test
    fun tabletsAndPadsReturnNeutralAmbiguous() {
        val tablets =
            listOf(
                DeviceInfo("Google", "google", "Pixel Tablet", "tangorpro", 1600),
                DeviceInfo("Xiaomi", "Xiaomi", "Xiaomi Pad 6", "pipa", 1800),
                DeviceInfo("samsung", "samsung", "Galaxy Tab S9", "gts9", 1600),
            )
        tablets.forEach { tablet ->
            assertEquals(
                ButtonLayout.Neutral(NeutralReason.AMBIGUOUS_ORDER_OR_SIDE),
                resolver.resolve(tablet),
                "Expected neutral ambiguous layout for tablet ${tablet.model}",
            )
        }
    }

    @Test
    fun tinyScreenHeightsReturnInvalidScreenHeightWithoutThrowing() {
        val tinyDevices =
            listOf(
                DeviceInfo("Google", "google", "Pixel 9a", "tegu", 5),
                DeviceInfo("Google", "google", "Pixel 7", "panther", 5),
                DeviceInfo("samsung", "samsung", "SM-S921B", "e1s", 5),
                DeviceInfo("samsung", "samsung", "SM-S921B", "e1s", 99),
            )
        tinyDevices.forEach { device ->
            assertEquals(
                ButtonLayout.Neutral(NeutralReason.INVALID_SCREEN_HEIGHT),
                resolver.resolve(device),
                "Expected INVALID_SCREEN_HEIGHT for height=${device.screenHeightPx}",
            )
        }
    }

    @Test
    fun clampingThatSqueezesVolumeRockerNearEdgeReturnsNeutral() {
        val galaxyS24 = DeviceInfo("samsung", "samsung", "SM-S921B", "e1s", 2340)
        assertEquals(
            ButtonLayout.Neutral(NeutralReason.INCONSISTENT_SYSTEM_VALUES),
            resolver.resolve(galaxyS24, SystemButtonReadings(powerYPx = 150)),
        )

        val pixel7 = DeviceInfo("Google", "google", "Pixel 7", "panther", 2400)
        assertEquals(
            ButtonLayout.Neutral(NeutralReason.INCONSISTENT_SYSTEM_VALUES),
            resolver.resolve(pixel7, SystemButtonReadings(powerYPx = 2250)),
        )

        // Mild clamping that shifts volumeUp by less than one rocker span still yields a valid layout.
        val mildClamp = resolver.resolve(galaxyS24, SystemButtonReadings(powerYPx = 400))
        val anchored = assertInstanceOf(ButtonLayout.Anchored::class.java, mildClamp)
        assertEquals(400, anchored.power.yPx)
        assertTrue(anchored.volumeUp.yPx < anchored.volumeDown.yPx)
        assertTrue(anchored.volumeDown.yPx < anchored.power.yPx)
    }
}
