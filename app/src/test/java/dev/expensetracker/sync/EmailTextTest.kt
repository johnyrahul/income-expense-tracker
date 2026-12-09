package dev.expensetracker.sync

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Properties
import javax.mail.Session
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart

/** Reading the text of bank alert emails with different MIME layouts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EmailTextTest {
    private val session = Session.getInstance(Properties())

    private fun alternative(plain: String, html: String): MimeMessage {
        val mp = MimeMultipart("alternative")
        mp.addBodyPart(MimeBodyPart().apply { setText(plain, "UTF-8", "plain") })
        mp.addBodyPart(MimeBodyPart().apply { setText(html, "UTF-8", "html") })
        return MimeMessage(session).apply { setContent(mp); saveChanges() }
    }

    private fun text(msg: MimeMessage) = GmailImporter.extractText(msg)

    @Test fun emptyPlainPartFallsBackToHtml() {
        val msg = alternative("", "<html><body><p>INR 420.00 was debited from your A/c no. XX1234 on 05-12-26 at SWIGGY.</p></body></html>")
        val t = text(msg)
        assertTrue(t, t.contains("SWIGGY"))
    }

    @Test fun plainPartIsUsedWhenItHasTheDetails() {
        val msg = alternative("Rs 250 debited at ZOMATO", "<p>Rs 250 debited at ZOMATO</p>")
        assertEquals("Rs 250 debited at ZOMATO", text(msg))
    }

    @Test fun staleShortPlainPartLosesToTheHtml() {
        val msg = alternative(
            "We are sorry that your Electricity bill payment for Rs.220.00 has failed.",
            "<p>Your bill payment of Electricity is successful.</p><p>Paid to Kerala Electricity</p><p>Paid Amount &#8377;220.00</p><p>Order Id 403-0000000-0000000</p>",
        )
        val t = text(msg)
        assertTrue(t, t.contains("is successful"))
    }

    @Test fun htmlEntitiesAreDecoded() {
        assertEquals("₹ 99 at A&B 'x'", GmailImporter.htmlToText("&#8377; 99 at A&amp;B &#39;x&#x27;"))
    }

    @Test fun storedTextGivesTheParserTheSameText() {
        val body = "\n\n\n   Dear Customer,\n\tRs 250 debited   from A/c XX1234 " + "x".repeat(9000)
        val stored = GmailImporter.squeeze(body).take(GmailImporter.STORED_BODY_CHARS)
        assertEquals("Dear Customer, Rs 250 debited from A/c XX1234", stored.take(45))
        // What the parser reads (at most 4,000 characters) is the same from the phone as from Gmail.
        assertEquals(body.replace(Regex("\\s+"), " ").trim().take(4000), stored.take(4000))
    }
}
