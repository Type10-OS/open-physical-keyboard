# SPDX-License-Identifier: MIT
#
# Swipes on the keys, key light, shortcuts and their settings. The makefile of the phone inherits
# this one and describes the phone, see docs/port.md.

PRODUCT_PACKAGES += \
    OpenPhysicalKeyboard \
    opk-key-handler \
    opk-trackpad.idc \
    opk-wheel.idc \
    opkd

SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += packages/apps/OpenPhysicalKeyboard/sepolicy
