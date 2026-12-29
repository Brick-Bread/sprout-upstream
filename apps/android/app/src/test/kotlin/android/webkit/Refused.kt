package android.webkit

/** An error of the web engine, which only classes of this package can make. */
class Refused : WebResourceError() {
    override fun getErrorCode() = WebViewClient.ERROR_CONNECT
    override fun getDescription() = "net::ERR_CONNECTION_REFUSED"
}
