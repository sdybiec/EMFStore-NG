/**
 * Copyright (c) 2026 <contributor> and others.
 * All rights reserved.   This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 *   <contributor> - Initial API and implementation
 */
package org.eclipse.emf.test.core.ecore;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Before;
import org.junit.Test;

/**
 * EcoreEList.contains answers false for an object that is not an EObject, whatever the list's size.
 * <p>
 * A dynamic class's list has Object as its data class, so from the fifth element on, the isInstance guard in contains
 * let any object through to a cast to InternalEObject (a containment) or EObject (a single-valued opposite).
 * EMF.Edit reaches it from ItemProviderAdapter.factorRemoveCommand, which asks every child list whether it contains
 * a selected FeatureMap.Entry: selecting a feature map row of a dynamic model then threw from the Delete action.
 * </p>
 */
public class EcoreEListContainsTest
{
  private static final Object NOT_AN_EOBJECT = "not an EObject";

  private EClass node;

  @Before
  public void setUp()
  {
    EPackage ePackage = EcoreFactory.eINSTANCE.createEPackage();
    ePackage.setName("p");
    ePackage.setNsPrefix("p");
    ePackage.setNsURI("urn:EcoreEListContainsTest");
    node = EcoreFactory.eINSTANCE.createEClass();
    node.setName("Node");
    ePackage.getEClassifiers().add(node);
  }

  @Test
  public void testContainment()
  {
    assertListAnswers(reference("children", true));
  }

  @Test
  public void testContainmentThatDoesNotResolveProxies()
  {
    EReference children = reference("children", true);
    children.setResolveProxies(false);
    assertListAnswers(children);
  }

  @Test
  public void testSingleValuedOpposite()
  {
    EReference owned = reference("owned", false);
    EReference owner = EcoreFactory.eINSTANCE.createEReference();
    owner.setName("owner");
    owner.setEType(node);
    node.getEStructuralFeatures().add(owner);
    owned.setEOpposite(owner);
    owner.setEOpposite(owned);
    assertListAnswers(owned);
  }

  private EReference reference(String name, boolean containment)
  {
    EReference reference = EcoreFactory.eINSTANCE.createEReference();
    reference.setName(name);
    reference.setEType(node);
    reference.setContainment(containment);
    reference.setUpperBound(-1);
    node.getEStructuralFeatures().add(reference);
    return reference;
  }

  /**
   * Fills the list one element at a time, past the size at which contains takes its optimized branch, asking at each
   * size about something that is not an EObject and about an element it holds.
   */
  @SuppressWarnings("unchecked")
  private void assertListAnswers(EReference feature)
  {
    EList<EObject> list = (EList<EObject>)EcoreUtil.create(node).eGet(feature);
    for (int size = 1; size <= 6; ++size)
    {
      EObject element = EcoreUtil.create(node);
      list.add(element);
      assertFalse("size " + size, list.contains(NOT_AN_EOBJECT));
      assertTrue("size " + size, list.contains(element));
    }
  }
}
