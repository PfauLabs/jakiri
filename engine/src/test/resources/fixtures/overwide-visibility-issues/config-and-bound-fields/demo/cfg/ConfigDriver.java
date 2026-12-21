package demo.cfg;

import org.springframework.beans.factory.annotation.Autowired;

public final class ConfigDriver {
    @Autowired
    private BoundDep boundDep;

    @Autowired
    private InstantiatedBoundDep instantiatedBoundDep = new InstantiatedBoundDep();

    private PlainUninstantiated plainUninstantiated;

    public String run() {
        var props = new AppProps();
        var pool = new AppProps.Pool();
        pool.setSize(8);
        props.setPool(pool);
        return props.getPool().getSize()
                + ":"
                + props.getPool().isEnabled()
                + ":"
                + props.getPool().internalHelper()
                + ":"
                + (boundDep != null)
                + ":"
                + (instantiatedBoundDep != null)
                + ":"
                + (plainUninstantiated != null);
    }
}
