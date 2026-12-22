package com.rubleuskia.foreignlanguagelearner.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class S3ArtifactUrlTest {
    @Test fun allowsVirtualHostedAndPathStyleBuckets() {
        assertTrue(
            S3ArtifactUrl.isAllowed("https://my-books.s3.eu-north-1.amazonaws.com/books/one.zip?X-Amz-Signature=abc"),
        )
        assertTrue(S3ArtifactUrl.isAllowed("https://s3.amazonaws.com/my-books/one.zip"))
        assertTrue(S3ArtifactUrl.isAllowed("https://my.books.s3.dualstack.eu-north-1.amazonaws.com:443/x"))
    }

    @Test fun refusesOtherHostsSchemesPortsAndBadBuckets() {
        assertFalse(S3ArtifactUrl.isAllowed("http://my-books.s3.eu-north-1.amazonaws.com/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://my-books.s3.eu-west-1.amazonaws.com/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://evil.com/s3.amazonaws.com/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://s3.amazonaws.com.evil.com/b/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://my-books.s3.eu-north-1.amazonaws.com:8443/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://user:pw@my-books.s3.eu-north-1.amazonaws.com/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://my-books.s3.eu-north-1.amazonaws.com/one.zip#part"))
        assertFalse(S3ArtifactUrl.isAllowed("https://s3.amazonaws.com/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://ab.s3.amazonaws.com/one.zip"))
        assertFalse(S3ArtifactUrl.isAllowed("https://1.2.3.4.s3.amazonaws.com/one.zip"))
        assertFalse(
            S3ArtifactUrl.isAllowed("https://Books.s3.amazonaws.com/one.zip".lowercase().replace("books", "bo..ks")),
        )
        assertFalse(S3ArtifactUrl.isAllowed("https://my-books.s3.eu-north-1.amazonaws.com"))
    }
}
