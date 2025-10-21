package xcache.framework

import java.io._
import xcache.config._ // Import all user configurations

object GenerateController extends App {
  // *** SELECT THE CONFIGURATION TO BUILD ***
  // To generate a different DSA's cache, simply change this line.
  // For example, to build the composite cache, change this to:
  // val configToBuild = CompositeConfig.config
  val configToBuild = GNNConfig.config

  // --- Setup File I/O ---
  val outputDir = "src/main/scala/xcache/generated/"
  new File(outputDir).mkdirs()
  val writer = new PrintWriter(new File(outputDir + "Controller.scala"))

  // --- Get FSM components from the selected Walker Template ---
  val walker = configToBuild.walker
  val states = walker.getStates.map(_.name)
  val routines = walker.getRoutines
  val transitions = walker.getTransitions
  val customEvents = walker.getEvents

  // --- Write the Generated Scala File ---
  writer.println("package xcache.generated")
  writer.println("import chisel3._")
  writer.println("import chisel3.util._")
  writer.println("import xcache.core._") // Import XAction and Routine class

  // Generate States enum from the collected state names
  writer.println("\nobject State extends ChiselEnum {")
  writer.println(s"  val ${states.distinct.mkString(", ")} = Value")
  writer.println("}")

  // Generate Events enum from standard events plus any custom ones
  val allEvents = Seq("Miss", "Hit", "DRAM_Resp_Ready") ++ customEvents
  writer.println("\nobject Event extends ChiselEnum {")
  writer.println(s"  val ${allEvents.distinct.mkString(", ")} = Value")
  writer.println("}")

  // Generate the GenRoutine object containing all routine definitions
  writer.println("\nobject GenRoutine {")
  routines.foreach { r =>
    writer.println(s"  val ${r.name} = ${r.logic}")
  }
  writer.println(s"  val default = new Routine(Seq(XAction.CTRL_FINISH))")
  writer.println("}")

  // Generate the state transition logic (the nextRoutine function)
  writer.println("\nobject nextRoutine {")
  writer.println("  def apply(state: State.Value, event: Event.Value): Routine = {")
  writer.println("    (state, event) match {")
  transitions.foreach { t =>
    writer.println(s"      case (State.${t.from}, Event.${t.on}) => GenRoutine.${t.run}")
  }
  writer.println("      case _ => GenRoutine.default // Default case for unhandled transitions")
  writer.println("    }")
  writer.println("  }")
  writer.println("}")

  writer.close()
  println(s" Generated controller files for ${walker.getClass.getSimpleName} into ${outputDir}Controller.scala")
}