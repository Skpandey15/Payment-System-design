package com.paygate.api.internal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Makes a demo shop when the app is started with --paygate.create-shop=NAME.
 * There is deliberately no web endpoint for this: the API contract has none.
 */
@Component
@ConditionalOnProperty("paygate.create-shop")
class CreateShopCommand implements ApplicationRunner {

    private final MerchantDirectory merchants;
    private final String name;

    CreateShopCommand(MerchantDirectory merchants, @Value("${paygate.create-shop}") String name) {
        this.merchants = merchants;
        this.name = name;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        var shop = merchants.register(name);
        // to the person's screen, never to a log: this is the only time the key exists outside their hands
        System.out.println("shop_id=" + shop.id());
        System.out.println("secret_key=" + shop.secretKey());
    }
}
