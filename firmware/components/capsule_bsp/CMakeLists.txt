idf_component_register(SRCS "capsule_bsp.c" INCLUDE_DIRS "." REQUIRES
    esp_driver_gpio esp_driver_i2c esp_driver_ledc esp_driver_spi esp_driver_sdspi
    esp_driver_usb_serial_jtag esp_adc fatfs sdmmc esp_timer esp_system)
