package com.rubleuskia.foreignlanguagelearner.core.account

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The external account a learner signs in with, through the hosted login of the Cognito pool (`SignInProvider` on iOS).
 * A Google and an Apple account of one person are two accounts: they are never joined by e-mail.
 */
@Serializable
enum class SignInProvider(
    /** The iOS raw value: the prefix of the profile identifier and the stored name of the provider. */
    val key: String,
    /** The provider's name in the pool: `identity_provider` of the login and `providerName` in the ID token. */
    val cognitoName: String,
    /** The provider's own name, which is not translated. */
    val title: String,
    val profile: AccountProfile.Provider,
) {
    @SerialName("google")
    GOOGLE("google", "Google", "Google", AccountProfile.Provider.GOOGLE),

    @SerialName("apple")
    APPLE("apple", "SignInWithApple", "Apple", AccountProfile.Provider.APPLE),
}
