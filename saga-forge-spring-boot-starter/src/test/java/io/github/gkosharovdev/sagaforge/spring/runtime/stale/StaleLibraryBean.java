package io.github.gkosharovdev.sagaforge.spring.runtime.stale;

/**
 * Stands in for a library bean compiled against a class that a newer dependency removed: loaded
 * through a class loader that hides {@link RemovedType}, its methods cannot be resolved (memory.md
 * G-ADOPT-14).
 */
public class StaleLibraryBean {

  /**
   * @return never called
   */
  public RemovedType describe() {
    return new RemovedType();
  }
}
