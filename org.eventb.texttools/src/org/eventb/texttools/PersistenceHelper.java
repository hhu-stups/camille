/**
 * (c) 2009 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package org.eventb.texttools;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.compare.Comparison;
import org.eclipse.emf.compare.Diff;
import org.eclipse.emf.compare.DifferenceKind;
import org.eclipse.emf.compare.DifferenceState;
import org.eclipse.emf.compare.EMFCompare;
import org.eclipse.emf.compare.Match;
import org.eclipse.emf.compare.diff.DefaultDiffEngine;
import org.eclipse.emf.compare.diff.IDiffEngine;
import org.eclipse.emf.compare.match.DefaultComparisonFactory;
import org.eclipse.emf.compare.match.DefaultEqualityHelperFactory;
import org.eclipse.emf.compare.match.IComparisonFactory;
import org.eclipse.emf.compare.match.IMatchEngine;
import org.eclipse.emf.compare.match.eobject.IEObjectMatcher;
import org.eclipse.emf.compare.match.impl.MatchEngineFactoryImpl;
import org.eclipse.emf.compare.match.impl.MatchEngineFactoryRegistryImpl;
import org.eclipse.emf.compare.merge.IMerger;
import org.eclipse.emf.compare.merge.IMerger.Registry;
import org.eclipse.emf.compare.merge.IMerger.RegistryImpl;
import org.eclipse.emf.compare.scope.DefaultComparisonScope;
import org.eclipse.emf.compare.scope.IComparisonScope;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eventb.emf.core.Attribute;
import org.eventb.emf.core.AttributeType;
import org.eventb.emf.core.CoreFactory;
import org.eventb.emf.core.EventBElement;
import org.eventb.emf.core.EventBNamedCommentedComponentElement;
import org.eventb.emf.core.machine.Machine;
import org.eventb.texttools.diffmerge.EventBDiffProcessor;
import org.eventb.texttools.diffmerge.EventBEObjectMatcher;
import org.eventb.texttools.model.texttools.TextRange;
import org.eventb.texttools.diffmerge.EventBMerger;
import org.eventb.texttools.prettyprint.PrettyPrinter;
import org.rodinp.core.IRodinFile;
import org.rodinp.core.RodinCore;
import org.rodinp.core.RodinDBException;

public class PersistenceHelper {

	public static final Boolean DEBUG = false;

	public static IResource getIResource(final Resource resource) {
		final URI uri = resource.getURI();
		if (uri.isPlatformResource()) {
			return ResourcesPlugin.getWorkspace().getRoot()
					.findMember(uri.toPlatformString(true));
		}

		return null;
	}

	public static void saveText(final Resource resource,
			final boolean overwrite, final IProgressMonitor monitor)
			throws CoreException {
		try {
			resource.save(Collections.EMPTY_MAP);

			/*
			 * Set the file's timestamp to the one stored with the text
			 * representation, so that isTextUptodate() recognizes the text as
			 * current when the file is opened again.
			 */
			final long textTimestamp = getTextTimestamp(resource);
			if (textTimestamp >= 0) {
				resource.setTimeStamp(textTimestamp);
				final IResource file = getIResource(resource);
				if (file != null && file.exists()) {
					file.setLocalTimeStamp(textTimestamp);
				}
			}
			/*
			 * The model is up to date with the saved file (the file system may
			 * have rounded the time stamp), see loadText()
			 */
			final File localFile = getLocalFile(resource);
			if (localFile != null) {
				resource.setTimeStamp(localFile.lastModified());
			}
		} catch (final IOException e) {
			throw new CoreException(new Status(IStatus.ERROR,
					TextToolsPlugin.PLUGIN_ID, "Saving to RodinDB failed", e));
		}
	}

	public static void addTextAnnotation(final Resource resource,
			final String textRepresentation, final long timeStamp)
			throws CoreException {
		final EventBNamedCommentedComponentElement component = getComponent(resource);
		if (component != null) {
			addTextAnnotation(component, textRepresentation, timeStamp);
		} else {
			throw new CoreException(new Status(IStatus.ERROR,
					TextToolsPlugin.PLUGIN_ID,
					"Resource has no EventBComponent"));
		}
	}

	public static void addTextAnnotation(final EventBElement element,
			final String textRepresentation, final long timeStamp) {
		final EMap<String, Attribute> attributes = element.getAttributes();

		// update text representation
		Attribute textAttribute = attributes
				.get(TextToolsPlugin.TYPE_TEXTREPRESENTATION.getId());
		if (textAttribute == null) {
			textAttribute = CoreFactory.eINSTANCE.createAttribute();
			textAttribute.setType(AttributeType.STRING);
			attributes.put(TextToolsPlugin.TYPE_TEXTREPRESENTATION.getId(),
					textAttribute);
		}
		textAttribute.setValue(textRepresentation);

		// update timestamp
		Attribute timeAttribute = attributes
				.get(TextToolsPlugin.TYPE_LASTMODIFIED.getId());
		if (timeAttribute == null) {
			timeAttribute = CoreFactory.eINSTANCE.createAttribute();
			timeAttribute.setType(AttributeType.LONG);
			attributes.put(TextToolsPlugin.TYPE_LASTMODIFIED.getId(),
					timeAttribute);
		}
		timeAttribute.setValue(timeStamp);
	}

	public static void addUsesAnnotation(final EventBElement element,
			final String usesStatements) {
		final EMap<String, Attribute> attributes = element.getAttributes();
		Attribute usesAttribute = attributes
				.get(TextToolsPlugin.TYPE_USESEXTENSION.getId());
		if (usesAttribute == null) {
			usesAttribute = CoreFactory.eINSTANCE.createAttribute();
			usesAttribute.setType(AttributeType.STRING);
			attributes.put(TextToolsPlugin.TYPE_USESEXTENSION.getId(),
					usesAttribute);
		}
		usesAttribute.setValue(usesStatements);

	}

	private static void mergeComponents(
			final EventBNamedCommentedComponentElement oldVersion,
			final EventBNamedCommentedComponentElement newVersion,
			final IProgressMonitor monitor) {
		long timeStart = System.currentTimeMillis();

		IComparisonFactory comparisonFactory = new DefaultComparisonFactory(
				new DefaultEqualityHelperFactory());

		IEObjectMatcher matcher = new EventBEObjectMatcher();

		IMatchEngine.Factory matchEngineFactory = new MatchEngineFactoryImpl(
				matcher, comparisonFactory);
		matchEngineFactory.setRanking(20);
		IMatchEngine.Factory.Registry matchEngineRegistry = new MatchEngineFactoryRegistryImpl();
		matchEngineRegistry.add(matchEngineFactory);

		IDiffEngine diffEngine = new DefaultDiffEngine(
				new EventBDiffProcessor());

		EMFCompare comparator = EMFCompare.builder()
				.setMatchEngineFactoryRegistry(matchEngineRegistry)
				.setDiffEngine(diffEngine).build();

		IComparisonScope scope = new DefaultComparisonScope(oldVersion,
				newVersion, null);

		long timeSetup = System.currentTimeMillis();
		if (DEBUG) {
			System.out.println("Setting up comparator took " + (timeSetup - timeStart) + " ms");
		}

		Comparison comparison = comparator.compare(scope);
		if (DEBUG) {
			System.out.println("Comparison stats: " + comparison.getMatches().size() + " matches, " + comparison.getDifferences().size() + " differences");
		}

		List<Diff> differences = comparison.getDifferences();

		long timeCompare = System.currentTimeMillis();
		if (DEBUG) {
			System.out.println("Comparing took " + (timeCompare - timeSetup) + " ms");
		}

		Registry registry = RegistryImpl.createStandaloneInstance();
		IMerger evbMerger = new EventBMerger();
		evbMerger.setRanking(100);
		registry.add(evbMerger);
		//BatchMerger bm = new BatchMerger(registry);
		//bm.copyAllRightToLeft(differences, null);

		for (Diff d : differences) {
			try {
				if (d.getState() != DifferenceState.MERGED && !shouldIgnoreDiff(d)) {
					evbMerger.copyRightToLeft(d, null);
				}
			} catch (RuntimeException e) {
				TextToolsPlugin.getDefault().getLog().error("Failed to apply diff while saving edit", e);
			}
		}

		/*
		 * The merge only transfers the text positions of elements that have
		 * changed. All other elements kept the positions of an older text (or
		 * none, e.g. after loading from the Rodin database). Problem markers
		 * of the static checker are placed in the editor with the help of
		 * these positions, so they were missing or shifted.
		 */
		for (final Match match : comparison.getMatches()) {
			updateTextPositions(match);
		}

		long timeApply = System.currentTimeMillis();
		if (DEBUG) {
			System.out.println("Merging changes took " + (timeApply - timeCompare) + " ms");
		}
	}

	/**
	 * Copies the text positions of the parsed elements (right side) to the
	 * matching elements of the model (left side), recursively.
	 */
	private static void updateTextPositions(final Match match) {
		final EObject left = match.getLeft();
		final EObject right = match.getRight();
		if (left instanceof EventBElement && right instanceof EventBElement) {
			final TextRange range = TextPositionUtil
					.getTextRange((EventBElement) right);
			if (range != null) {
				TextPositionUtil.annotatePosition((EventBElement) left, range);
			}
		}
		for (final Match submatch : match.getSubmatches()) {
			updateTextPositions(submatch);
		}
	}

	// for some reasons, there are still problematic diffs:
	// usually, they can be identified as follows:
	// 1. right = null, i.e. Camille does not hold this element
	// 2. ADD, i.e. the "nothing" coming from Camille is added to the EMF model
	// => we drop the diff before we screw up the database
	// Obviously it would be better not to generate the diff at all...
	private static boolean shouldIgnoreDiff(Diff d) {
		return d.getKind() == DifferenceKind.ADD && d.getMatch().getRight() == null;
	}

	public static void mergeRootElement(final Resource resource,
			final EventBNamedCommentedComponentElement newVersion,
			final IProgressMonitor monitor) {
		final EventBNamedCommentedComponentElement component = getComponent(resource);
		if (component != null) {
			if (component.eClass() != newVersion.eClass()) {
				/*
				 * E.g. a context pasted into a machine file. Comparing both
				 * would delete the complete content of the component.
				 */
				TextToolsPlugin.getDefault().getLog().warn(
						"Not merging " + newVersion.eClass().getName()
								+ " into " + component.eClass().getName()
								+ " '" + component.getName() + "'");
				return;
			}

			if (component.getName() != null
					&& !component.getName().equals(newVersion.getName())) {
				/*
				 * The component name is defined by the file name. If the text
				 * contains a different name (e.g. copied from another file),
				 * the root elements would not match and the whole content of
				 * the component would be discarded.
				 */
				newVersion.setName(component.getName());
			}

			long start = System.currentTimeMillis();
			mergeComponents(component, newVersion, monitor);
			long end = System.currentTimeMillis();
			resource.setModified(true);
			resource.eSetDeliver(true);
			if (DEBUG) {
				System.out
						.println("Time to merge components: " + (end - start));
			}
		} else {
			resource.getContents().add(newVersion);
		}
	}

	public static String loadText(final Resource resource,
			final String linebreak) throws IOException {
		final File file = getLocalFile(resource);
		if (file != null) {
			/*
			 * Reload the model if the file was changed since it was loaded or saved. The time stamp of the
			 * text in the cached model cannot decide this: it is renewed whenever the editor merges a text
			 * into the model. Otherwise an outdated text would be shown again and again after external changes.
			 */
			refresh(resource);
			if (resource.isLoaded() && resource.getTimeStamp() != file.lastModified()) {
				revertRodinFile(resource);
				resource.unload();
			}
		}

		// make sure resource is loaded
		load(resource, file);

		// check if we have the most recent text representation
		if (isTextUptodate(resource)) {
			// we should find a text representation in the EMF
			final String text = getTextAnnotation(resource);

			if (text != null) {
				return adaptComponentName(text, getComponent(resource));
			}
		}

		/*
		 * Reload resource to get latest changes. This is necessary if the model
		 * was already loaded and external changes have occured meanwhile. Then
		 * unloading+loading makes sure the EMF persistence loads those changes.
		 */
		resource.unload();
		load(resource, file);

		// pretty-print the machine/context
		final EventBNamedCommentedComponentElement rootElement = getComponent(resource);
		if (rootElement != null) {
			return getPrettyPrint(rootElement, linebreak);
		} else {
			throw new IOException(
					"Cannot find load Event-B component: No machine/context found");
		}
	}

	/**
	 * @return the file of a resource in the local file system or <code>null</code>
	 */
	private static File getLocalFile(final Resource resource) {
		final IResource file = getIResource(resource);
		if (file == null || file.getLocation() == null) {
			return null;
		}
		return file.getLocation().toFile();
	}

	private static void refresh(final Resource resource) {
		final IResource file = getIResource(resource);
		try {
			file.refreshLocal(IResource.DEPTH_ZERO, null);
		} catch (final CoreException e) {
			TextToolsPlugin.getDefault().getLog().log(new Status(
					IStatus.WARNING, TextToolsPlugin.PLUGIN_ID,
					"Cannot refresh " + file.getFullPath(), e));
		}
	}

	/**
	 * Makes the Rodin database read the changed file again. Normally the
	 * database notices changes of files itself, but the notification is
	 * deferred during workspace operations, e.g. when the user replaces the
	 * editor content after a change by another tool. Changes in the database
	 * which are not saved yet (by the Rodin editors) are kept.
	 */
	private static void revertRodinFile(final Resource resource) {
		final IResource file = getIResource(resource);
		final IRodinFile rodinFile = file instanceof IFile ? RodinCore.valueOf((IFile) file) : null;
		if (rodinFile == null) {
			return;
		}
		try {
			if (!rodinFile.hasUnsavedChanges()) {
				rodinFile.revert();
			}
		} catch (final RodinDBException e) {
			TextToolsPlugin.getDefault().getLog().log(new Status(
					IStatus.WARNING, TextToolsPlugin.PLUGIN_ID,
					"Cannot reload " + file.getFullPath(), e));
		}
	}

	/**
	 * Loads the resource if it is not loaded and remembers the time stamp of
	 * the loaded file, which detects later changes of the file by other tools.
	 *
	 * @param file the file of the resource, may be <code>null</code>
	 */
	private static void load(final Resource resource, final File file) throws IOException {
		if (!resource.isLoaded()) {
			final long fileTimestamp = file != null ? file.lastModified() : 0;
			resource.load(Collections.EMPTY_MAP);
			if (file != null) {
				resource.setTimeStamp(fileTimestamp);
			}
		}
	}

	/**
	 * Makes sure the name in the text matches the name of the component.
	 * <p>
	 * When a machine/context file is renamed in Rodin, or text from another
	 * component was pasted and saved, the stored text still contains the old
	 * name. Previously the whole text was thrown away in this case and
	 * replaced by a pretty-print of the database (losing comments, formatting
	 * and - if saving had failed - the user's changes). Now only the name is
	 * replaced.
	 * </p>
	 */
	private static String adaptComponentName(final String text,
			final EventBNamedCommentedComponentElement rootElement) {
		if (rootElement == null || rootElement.getName() == null) {
			return text;
		}

		final ComponentNameUtil.NameInfo nameInfo = ComponentNameUtil
				.findComponentName(text);
		if (nameInfo == null || nameInfo.name.equals(rootElement.getName())) {
			// unparsable text is shown as is, the editor will mark the errors
			return text;
		}

		final ComponentNameUtil.Kind expectedKind = rootElement instanceof Machine ? ComponentNameUtil.Kind.MACHINE
				: ComponentNameUtil.Kind.CONTEXT;
		if (nameInfo.kind != expectedKind) {
			// wrong component type, the editor reports this as an error
			return text;
		}

		return ComponentNameUtil.replaceComponentName(text, nameInfo,
				rootElement.getName());
	}

	public static String getTextAnnotation(final Resource resource) {
		final EMap<String, Attribute> attributes = getAttributesMap(resource);
		if (attributes != null) {
			final Attribute attr = attributes
					.get(TextToolsPlugin.TYPE_TEXTREPRESENTATION.getId());

			if (attr != null) {
				return (String) attr.getValue();
			}
		}

		return null;
	}

	public static EClass getComponentType(final Resource resource) {
		final EventBNamedCommentedComponentElement component = getComponent(resource);

		if (component != null) {
			return component.eClass();
		}

		return null;
	}

	private static EventBNamedCommentedComponentElement getComponent(
			final Resource resource) {
		final EList<EObject> contents = resource.getContents();
		if (contents.size() > 0
				&& contents.get(0) instanceof EventBNamedCommentedComponentElement) {
			return (EventBNamedCommentedComponentElement) contents.get(0);
		}

		return null;
	}

	/**
	 * Extracts the timestamp of the latest saved text representation from the
	 * EMF and returns it.
	 * 
	 * @param resource
	 * @return timestamp or <code>System.currentTimeMillis();</code> if none is
	 *         found
	 */
	private static long getTextTimestamp(final Resource resource) {
		final EMap<String, Attribute> attributes = getAttributesMap(resource);
		if (attributes != null) {
			final Attribute attr = attributes
					.get(TextToolsPlugin.TYPE_LASTMODIFIED.getId());
			return attr != null ? (Long) attr.getValue() : -1;
		}

		return -1;
	}

	private static EMap<String, Attribute> getAttributesMap(
			final Resource resource) {
		final EList<EObject> contents = resource.getContents();
		if (contents.size() > 0) {
			final EObject object = contents.get(0);
			if (object instanceof EventBNamedCommentedComponentElement) {
				final EventBNamedCommentedComponentElement component = (EventBNamedCommentedComponentElement) object;
				return component.getAttributes();
			}
		}

		return null;
	}

	/**
	 * Checks if the text representation saved in the EMF is up-to-date. The
	 * timestamps in the EMF and of the underlying file are compared for this
	 * decision.
	 * 
	 * @param resource
	 * @return <code>true</code> if there was no external change and the text
	 *         representation is still up-to-date
	 */
	private static boolean isTextUptodate(final Resource resource) {
		final long textTimestamp = getTextTimestamp(resource);

		try {
			final IResource file = getIResource(resource);
			if (file == null) {
				return false;
			}
			// refresh to get latest timestamp
			file.refreshLocal(IResource.DEPTH_ONE, null);
			final long resourceTimestamp = file.getLocalTimeStamp();

			// easy case: text is newer than resource
			if (textTimestamp >= resourceTimestamp) {
				return true;
			}

			final long diff = resourceTimestamp - textTimestamp;

			// tolerate 50ms offset (time to save file)
			// FIXME this is ugly!!!
			if (diff < 50) {
				return true;
			}
		} catch (final CoreException e) {
			TextToolsPlugin
					.getDefault()
					.getLog()
					.log(new Status(IStatus.ERROR, TextToolsPlugin.PLUGIN_ID,
							"Error checking file timestamps", e));
		}

		return false;
	}

	private static String getPrettyPrint(final EventBElement rootElement,
			final String linebreak) {
		final StringBuilder buffer = new StringBuilder();
		new PrettyPrinter(buffer, linebreak, null).prettyPrint(rootElement);

		return buffer.toString();
	}
}
