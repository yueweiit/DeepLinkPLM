package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CrmCatalogClientTest {
    @Test void usesTheConfiguredContextAndParsesTheExternalResponseEnvelope() throws Exception {
        var requests=new ArrayList<String>();
        var upgradeRequests=new AtomicInteger();
        var json=new ObjectMapper();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/crm/api/external/product/v2/",exchange -> {
            try {
                requests.add(exchange.getRequestMethod()+" "+exchange.getRequestURI());
                requests.add(exchange.getRequestHeaders().getFirst("X-API-Key"));
                if (exchange.getRequestHeaders().containsKey("Upgrade")) upgradeRequests.incrementAndGet();
                byte[] payload=exchange.getRequestBody().readAllBytes();
                boolean sync=exchange.getRequestURI().getPath().endsWith("/sync");
                if (sync) {
                    requests.add(json.readTree(payload).path("action").asText());
                    write(exchange,200,"{\"code\":200,\"data\":{\"publication\":\"PUBLISHED\",\"skus\":[]}}");
                } else {
                    write(exchange,400,"{\"code\":400,\"message\":\"外部标识尚未建档\"}");
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var properties=new CrmCatalogProperties();
            properties.setEnabled(true);
            properties.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/crm/");
            properties.setApiKey("isolated-test-key");
            var client=new CrmCatalogClient(properties,json);
            assertThat(client.result(35).isNull()).isTrue();
            assertThat(client.sync(Map.of("action","PUBLISH")).path("publication").asText()).isEqualTo("PUBLISHED");
            assertThat(requests.get(0)).startsWith("GET /crm/api/external/product/v2/result?")
                    .contains("externalSystem=PLM","externalProductId=35");
            assertThat(requests.subList(1,requests.size())).containsExactly(
                    "isolated-test-key","POST /crm/api/external/product/v2/sync","isolated-test-key","PUBLISH");
            assertThat(upgradeRequests.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test void readsTheExternalResponseInsideTheLegacyCrmResultHolder() throws Exception {
        var calls=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/external/product/brand/list",exchange -> {
            try {
                if (calls.getAndIncrement()==0) {
                    write(exchange,200,"""
                            {"code":100200,"message":"success","data":{"code":200,"message":"success",
                              "data":[{"id":"brand-1","brandName":"Apple"}]}}
                            """);
                } else {
                    write(exchange,200,"""
                            {"code":100200,"message":"success","data":{"code":400,"message":"品牌资料不可用","data":null}}
                            """);
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var properties=new CrmCatalogProperties();
            properties.setEnabled(true);
            properties.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
            properties.setApiKey("isolated-test-key");
            var client=new CrmCatalogClient(properties,new ObjectMapper());
            var brands=client.brands();
            assertThat(brands.isArray()).isTrue();
            assertThat(brands.get(0).path("id").asText()).isEqualTo("brand-1");
            assertThatThrownBy(client::brands).isInstanceOf(CrmCatalogClient.Failure.class)
                    .hasMessage("CRM 品牌资料不可用");
        } finally {
            server.stop(0);
        }
    }

    @Test void readsColorTranslationsOnEveryPageByExactShortCode() throws Exception {
        var pages = new ArrayList<Integer>();
        var json = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/external/product/color/list", exchange -> {
            try {
                int page = json.readTree(exchange.getRequestBody()).path("page").asInt();
                pages.add(page);
                if (page == 1) {
                    write(exchange, 200, """
                            {"code":200,"data":{"total":2,"records":[
                              {"colorShortCode":"01","colorCode":"02","colorNameEn":"Purple","colorNameEs":"Morado"}]}}
                            """);
                } else {
                    write(exchange, 200, """
                            {"code":200,"data":{"total":2,"records":[
                              {"colorShortCode":"02","colorCode":"black","colorNameEn":" Black ","colorNameEs":"Negro"}]}}
                            """);
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var properties = new CrmCatalogProperties();
            properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.setApiKey("isolated-test-key");
            var client = new CrmCatalogClient(properties, json);

            assertThat(client.colorTranslationsByCode())
                    .containsOnlyKeys("01", "02")
                    .containsEntry("01", new CrmCatalogClient.ColorTranslations("Purple", "Morado"))
                    .containsEntry("02", new CrmCatalogClient.ColorTranslations("Black", "Negro"));
            assertThat(pages).containsExactly(1, 2);
        } finally {
            server.stop(0);
        }
    }

    private static void write(com.sun.net.httpserver.HttpExchange exchange,int status,String json) throws java.io.IOException {
        byte[] body=json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type","application/json; charset=utf-8");
        exchange.sendResponseHeaders(status,body.length);
        exchange.getResponseBody().write(body);
    }
}
