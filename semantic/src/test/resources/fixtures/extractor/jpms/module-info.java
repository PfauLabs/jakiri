module demo.mod {
    exports demo.api;
    provides demo.api.Spi with demo.internal.SpiImpl;
}
