# SPDX-License-Identifier: MIT
#
# The keyboard of the Unihertz Titan 2 Elite. docs/port.md explains each part. Copy this folder to
# device/unihertz/titan2elite/keyboard and inherit this file from the makefile of the product.

$(call inherit-product, packages/apps/OpenPhysicalKeyboard/keyboard.mk)

# Key layout, characters, and the surface that Android must not open itself
PRODUCT_PACKAGES += \
    TitanKey.idc \
    TitanKey.kcm \
    TitanKey.kl \
    Titan2EliteKeyLayout \
    excluded-input-devices.xml \
    mtk-pmic-keys.kl

PRODUCT_SYSTEM_EXT_PROPERTIES += \
    ro.opk.input.keyboard=TitanKey \
    ro.opk.input.touchpad=touchPad \
    ro.opk.input.side_keys=mtk-pmic-keys \
    ro.opk.input.touchscreen=fts_ts \
    ro.opk.key.side=249 \
    ro.opk.key.fn=251 \
    ro.opk.key.quiet=253 \
    ro.opk.display.width=1080 \
    ro.opk.display.height=1200 \
    ro.opk.touchpad.height=600 \
    ro.opk.touchpad.units_per_mm=16 \
    ro.opk.backlight.node=/sys/devices/platform/keypad_led/keyled_brightness \
    ro.opk.backlight.min=11 \
    ro.opk.backlight.dimmest=20 \
    ro.opk.backlight.max=100

# The daemon needs the density of the display. The vendor sets another value.
PRODUCT_PRODUCT_PROPERTIES += \
    ro.sf.lcd_density=300

# Drawing of the keyboard in the settings
DEVICE_PACKAGE_OVERLAYS += device/unihertz/titan2elite/keyboard/overlay

SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += device/unihertz/titan2elite/keyboard/sepolicy

PRODUCT_SOONG_NAMESPACES += device/unihertz/titan2elite/keyboard
