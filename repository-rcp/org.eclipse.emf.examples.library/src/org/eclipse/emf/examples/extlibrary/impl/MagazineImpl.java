/**
 */
package org.eclipse.emf.examples.extlibrary.impl;

import org.eclipse.emf.ecore.EClass;

import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Magazine;

/**
 * <!-- begin-user-doc -->
 * An implementation of the model object '<em><b>Magazine</b></em>'.
 * <!-- end-user-doc -->
 *
 * @generated
 */
public class MagazineImpl extends PeriodicalImpl implements Magazine {
	/**
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @generated
	 */
	protected MagazineImpl() {
		super();
	}

	/**
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @generated
	 */
	@Override
	protected EClass eStaticClass() {
		return EXTLibraryPackage.Literals.MAGAZINE;
	}

} //MagazineImpl
