package com.rubleuskia.foreignlanguagelearner.data.model

import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import java.util.UUID

/** The uppercase form Foundation's `UUID.uuidString` uses: folder names and JSON values match iOS byte for byte. */
fun UUID.iosString(): String = UuidSerializer.format(this)

/** `UUID(uuidString:)`: exactly the 8-4-4-4-12 hexadecimal form, or null. */
fun uuidOrNull(value: String): UUID? = UuidSerializer.parseOrNull(value)
