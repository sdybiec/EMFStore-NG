package probe;

import java.io.Serializable;

/**
 * A test-only Serializable class deliberately outside {@code com.humanfactor.emf.repository.*} and
 * not a JDK/Hessian built-in — a stand-in for a deserialization-gadget class, used to prove the
 * Hessian RPC type-allowlist refuses to construct anything the domain allowlist does not name.
 */
public class OutsideDomainType implements Serializable {

    public String payload = "gadget";
}
