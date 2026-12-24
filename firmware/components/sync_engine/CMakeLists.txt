idf_component_register(SRCS "sync_engine.c" INCLUDE_DIRS "." REQUIRES
    config_store capsule_bsp notes_store esp_wifi esp_event esp_netif esp_http_client
    mbedtls esp_timer json)
