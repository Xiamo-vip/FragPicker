package com.fragpicker.usage;

import com.fragpicker.integration.chat.ChatModelProperties;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fragpicker.usage")
public record UsageProperties(String currency,String pricingModel,BigDecimal inputPerMillion,BigDecimal outputPerMillion,int inputTokenCeiling) {
    public record Quote(String model,boolean providerEnabled,String currency,BigDecimal inputPerMillion,BigDecimal outputPerMillion,
        int inputTokenCeiling,int outputTokenCeiling,BigDecimal perRequestReserve,String fingerprint,boolean priced) {}
    public void validate(){
        if(currency==null || !currency.matches("[A-Z]{3}") || inputTokenCeiling<8192 || inputTokenCeiling>2000000)
            throw new IllegalStateException("Invalid model usage currency/input ceiling");
        if((inputPerMillion==null)!=(outputPerMillion==null))throw new IllegalStateException("Both usage token rates are required together");
        for(var rate:new BigDecimal[]{inputPerMillion,outputPerMillion})if(rate!=null && (rate.signum()<0 || rate.scale()>8 || rate.compareTo(new BigDecimal("1000000"))>0))
            throw new IllegalStateException("Invalid usage token rate");
        if(inputPerMillion!=null && (pricingModel==null || pricingModel.isBlank() || pricingModel.length()>128))
            throw new IllegalStateException("AI_USAGE_PRICING_MODEL is required with rates");
    }
    public Quote quote(ChatModelProperties chat){
        validate();String model=chat.model()==null || chat.model().isBlank()?"UNCONFIGURED":chat.model();
        if(model.length()>128 || model.codePoints().anyMatch(Character::isISOControl))throw new IllegalStateException("Invalid usage model name");
        int output=chat.maxOutputTokens()==null?4096:chat.maxOutputTokens();
        if(output<1 || output>32768)throw new IllegalStateException("Invalid usage output ceiling");
        boolean priced=model.equals(pricingModel) && inputPerMillion!=null;
        BigDecimal in=priced?inputPerMillion:null,out=priced?outputPerMillion:null;
        String config=String.join("\n","managed-text-v6:ENRICHMENT,DIGEST,CHAT,CLAIM_COMPARE,REVIEW_GENERATE,FEYNMAN_FEEDBACK",String.valueOf(chat.baseUrl()),model,currency,
            in==null?"?":in.stripTrailingZeros().toPlainString(),out==null?"?":out.stripTrailingZeros().toPlainString(),""+inputTokenCeiling,""+output);
        String fingerprint;
        try{fingerprint=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(config.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        return new Quote(model,chat.enabled(),currency,in,out,inputTokenCeiling,output,priced?cost(inputTokenCeiling,output,in,out):null,fingerprint,priced);
    }
    public static BigDecimal cost(long input,long output,BigDecimal in,BigDecimal out){
        if(input<0 || output<0)throw new IllegalArgumentException("Negative usage");
        return in.multiply(BigDecimal.valueOf(input)).add(out.multiply(BigDecimal.valueOf(output)))
            .divide(BigDecimal.valueOf(1000000),8,RoundingMode.CEILING);
    }
}
