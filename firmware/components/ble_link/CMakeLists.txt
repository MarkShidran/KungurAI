idf_component_register(SRCS "ble_link.c" INCLUDE_DIRS "." REQUIRES
    config_store capsule_bsp notes_store note_logic esp_timer json bt)
