package jp.vemi.mirel.foundation.service.impl;

import jp.vemi.mirel.foundation.service.EmailService;
import jp.vemi.mirel.foundation.service.EmailTemplateService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import java.io.IOException;
import java.io.StringReader;
import java.util.Map;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;

/** Cloudflare transactional Email Sending with unchanged EmailService contract. */
@Service
@ConditionalOnProperty(name = "email.provider", havingValue = "cloudflare")
@Slf4j
public class CloudflareEmailServiceImpl implements EmailService {
    private final CloudflareEmailSender sender;
    private final EmailTemplateService templateService;

    public CloudflareEmailServiceImpl(@Value("${email.cloudflare.account-id}") String accountId,
                                     @Value("${email.cloudflare.api-token}") String token,
                                     @Value("${email.cloudflare.from}") String from,
                                     EmailTemplateService templateService) {
        this.sender=CloudflareEmailSender.production(accountId,token,from);
        this.templateService=templateService;
    }

    @Override public void sendTemplateEmail(String to,String subject,String templateName,Map<String,Object> variables){
        sendHtmlEmail(to,subject,templateService.processTemplate(templateName,variables));
    }
    @Override public void sendPlainTextEmail(String to,String subject,String body){
        if(body==null)throw new RuntimeException("\u30e1\u30fc\u30eb\u9001\u4fe1\u306b\u5931\u6557\u3057\u307e\u3057\u305f");
        send(to,subject,body,"<html><body><pre>"+HtmlUtils.htmlEscape(body)+"</pre></body></html>");
    }
    @Override public void sendHtmlEmail(String to,String subject,String htmlBody){
        send(to,subject,toPlainText(htmlBody),htmlBody);
    }
    private void send(String to,String subject,String text,String html){
        try{sender.send(to,subject,text,html);log.info("Cloudflare email accepted");}
        catch(CloudflareEmailSender.DeliveryFailure e){log.warn("Cloudflare email not accepted: category={}",e.category());throw e;}
    }

    // Parse locally; no external document loads, and retain actionable link URLs in
    // plain text (including existing OTP and tokenized account/password links).
    static String toPlainText(String html){
        if(html==null)return "";
        StringBuilder text=new StringBuilder();
        try{
            new ParserDelegator().parse(new StringReader(html),new HTMLEditorKit.ParserCallback(){
                private int ignoredDepth;
                private String link;
                @Override public void handleStartTag(HTML.Tag tag,MutableAttributeSet attrs,int pos){
                    if(tag==HTML.Tag.BODY)ignoredDepth=0;
                    if(tag==HTML.Tag.STYLE||tag==HTML.Tag.SCRIPT||tag==HTML.Tag.HEAD){ignoredDepth++;return;}
                    if(ignoredDepth>0)return;
                    if(tag==HTML.Tag.A){Object href=attrs.getAttribute(HTML.Attribute.HREF);link=href instanceof String s&&(s.startsWith("https://")||s.startsWith("http://"))?s:null;}
                    if(tag==HTML.Tag.P||tag==HTML.Tag.DIV||tag==HTML.Tag.H1||tag==HTML.Tag.H2||tag==HTML.Tag.LI)text.append('\n');
                }
                @Override public void handleEndTag(HTML.Tag tag,int pos){
                    if(tag==HTML.Tag.STYLE||tag==HTML.Tag.SCRIPT||tag==HTML.Tag.HEAD){ignoredDepth=Math.max(0,ignoredDepth-1);return;}
                    if(ignoredDepth>0)return;
                    if(tag==HTML.Tag.A&&link!=null){text.append("\n").append(link).append("\n");link=null;}
                    if(tag==HTML.Tag.P||tag==HTML.Tag.DIV||tag==HTML.Tag.LI)text.append('\n');
                }
                @Override public void handleSimpleTag(HTML.Tag tag,MutableAttributeSet attrs,int pos){if(ignoredDepth==0&&tag==HTML.Tag.BR)text.append('\n');}
                @Override public void handleText(char[] data,int pos){if(ignoredDepth==0)text.append(data).append(' ');}
            },true);
        }catch(IOException e){throw new RuntimeException("\u30e1\u30fc\u30eb\u9001\u4fe1\u306b\u5931\u6557\u3057\u307e\u3057\u305f");}
        return text.toString().replaceAll("[ \t]+\n","\n").replaceAll("\n{3,}","\n\n").strip();
    }
}
