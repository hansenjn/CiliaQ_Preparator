package ciliaQ_Prep_jnh.canny3d_thresholder;

import ij.IJ;
import ij.ImagePlus;
import ij.macro.Interpreter;

public class Processing {

	/**
	 * Canny 3D Thresholder - Processing class
	 * @author Sebastian Rassmann
	 * 
	 * This code was retrieved from https://github.com/sRassmann/canny3d-thresholder, version v0.1.0; Code was adapted by 
	 * @author Jan N. Hansen
	 * to fit into the CiliaQ_Preparator.
	 * Last modification: December 8, 2026.
	 * 
	 * Wraps the logic and real processing of the generated plugin.
	 * 
	 * @param pS ProcessSettings of the task
	 * @param pD Reference to ProgressDialog
	 * @param appliedThresholdValues receives { low, high }, the thresholds applied, for the report (may be null)
	 * @return
	 */

	public static ImagePlus doProcessing(ImagePlus thrChannel, ProcessSettings pS, ciliaQ_Prep_jnh.ProgressReporter pD,
			double [] appliedThresholdValues) {
		// New in V0.2.1: function was separated into three functions, so that the thresholds can come from the edges
		// of several time steps (CiliaQPrepMain.segmentUsingCanny3D); one time step gives the same result as before.
		ImagePlus edges = edges(thrChannel, pS, pD);
		double [] thr;
		try{
			thr = thresholds(edges, pS);
		}catch(Throwable e){
			edges.changes = false;
			edges.close();
			throw e;
		}
		if(appliedThresholdValues != null){
			appliedThresholdValues [0] = thr [0];
			appliedThresholdValues [1] = thr [1];
		}
		return binarize(edges, thr [0], thr [1], pD);
	}

	/**
	 * The first part: the Gaussian blur and the edge filter. Closes thrChannel.
	 * @return the edges; binarize closes them
	 */
	public static ImagePlus edges(ImagePlus thrChannel, ProcessSettings pS, ciliaQ_Prep_jnh.ProgressReporter pD) {
		// CiliaQ Preparator V0.2.0 update: run the 3D-Suite commands (which normally create and display new images)
		// without visible windows. Interpreter.batchMode is the public field the (non-visible)
		// setBatchMode() toggles internally.
		boolean previousBatch = Interpreter.isBatchMode();
		Interpreter.batchMode = true;
		ImagePlus edges = null;
		try{
			pD.updateBarText("Canny 3D: performing edge detection");
			IJ.run(thrChannel, "Gaussian Blur...", "sigma=" + pS.gaussSigma + " stack");
			IJ.run(thrChannel, "3D Edge and Symmetry Filter",
					"alpha=" + pS.cannyAlpha + " radius=10 normalization=10 scaling=2 improved");
			edges = Interpreter.getLastBatchModeImage(); //New in V0.2.0 where we use batchmode: we replaced WindowManager.getCurrentImage().
			if (edges == null || edges == thrChannel) // as in doHysteresisThreshold: the command gave no image
				throw new RuntimeException("3D Edge and Symmetry Filter returned no image - is the 3D ImageJ Suite installed?");
			thrChannel.hide();
			thrChannel.changes = false;
			thrChannel.close();	// New in V0.2.1: closed here, so that a time-lapse keeps only the edges of its time steps
	//		edges.hide();
			return edges;
		} catch (Throwable e) {
			// New in V0.2.1: Throwable, not only RuntimeException, so an Error cleans up too; rethrown unchanged

			// Clean up any partial results so they cannot be flushed to screen on exit.
			if (edges != null) {
				edges.changes = false;
				edges.close();
			}
			thrChannel.changes = false; // New in V0.2.1: the input copy too, which only the success path closed
			thrChannel.close();
			throw e; // caller (segmentUsingCanny3D) logs and does break running
		}finally {
			// Always restore whatever batch state we found, even on exception.
			Interpreter.batchMode = previousBatch;
		}
	}

	/**
	 * The second part: the low and the high threshold, custom or from the stack histogram of edges.
	 * @param edges	the edges of one time step, or those of all time steps as one stack
	 * @return { low, high }
	 */
	public static double [] thresholds(ImagePlus edges, ProcessSettings pS) {
		boolean previousBatch = Interpreter.isBatchMode();
		Interpreter.batchMode = true;
		try{
			double lowThr, highThr;
			if (pS.customValueForLowThreshold()) {
				/** Bug fixed in V0.2.1, before the if clause was just checking whether algorithm was "Custom" but in fact the algorithm was
				  * called "Custom Value" so this could never be true */
				lowThr = pS.lowThr; // use custom value
			} else {
				IJ.setAutoThreshold(edges, pS.lowThrAlgorithm + " dark stack");
				lowThr = edges.getProcessor().getMinThreshold(); // calculate from stack
			}
			if (pS.customValueForHighThreshold()) {
				/** Bug fixed in V0.2.1, before the if clause was just checking whether algorithm was "Custom" but in fact the algorithm was
				  * called "Custom Value" so this could never be true */
				highThr = pS.highThr; // use custom value
			} else {
				IJ.setAutoThreshold(edges, pS.highThrAlgorithm + " dark stack");
				highThr = edges.getProcessor().getMinThreshold(); // calculate from stack
			}
			return new double [] {lowThr, highThr};
		}finally {
			Interpreter.batchMode = previousBatch;
		}
	}

	/**
	 * The third part: hysteresis thresholding of edges, 8-bit, holes filled. Closes edges.
	 * @return the binary image
	 */
	public static ImagePlus binarize(ImagePlus edges, double lowThr, double highThr, ciliaQ_Prep_jnh.ProgressReporter pD) {
		boolean previousBatch = Interpreter.isBatchMode();
		Interpreter.batchMode = true;
		ImagePlus bin = null;
		try{
			pD.updateBarText("Canny 3D: thresholding image");
			IJ.run(edges, "3D Hysteresis Thresholding", "high=" + highThr + " low=" + lowThr);
			bin = Interpreter.getLastBatchModeImage(); //New in V0.2.0 where we use batchmode: we replaced WindowManager.getCurrentImage().
			if (bin == null || bin == edges) // the same check
				throw new RuntimeException("3D Hysteresis Thresholding returned no image - is the 3D ImageJ Suite installed?");
			bin.hide();
			edges.changes = false;
			edges.close();

			IJ.run(bin, "8-bit", "");

			if(bin.getNSlices()==1) {
				IJ.run(bin, "Fill Holes", "");
			}else {
				IJ.run(bin, "3D Fill Holes", "");
			}

			Interpreter.removeBatchModeImage(bin);
			return bin;
		} catch (Throwable e) {
			// Clean up any partial results so they cannot be flushed to screen on exit.
			edges.changes = false;
			edges.close();
			if (bin != null) {
				bin.changes = false;
				bin.close();
			}
			throw e;
		}finally {
			Interpreter.batchMode = previousBatch;
		}
	}
}
