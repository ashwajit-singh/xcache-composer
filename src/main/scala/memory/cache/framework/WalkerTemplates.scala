package xcache.framework

import chisel3._

// These case classes provide a structured way to define the components of a Finite State Machine (FSM).
// The generator will use these to construct the final controller code.
case class FsmState(name: String)
case class FsmRoutine(name: String, logic: String) // 'logic' is a string of generated Scala code for the routine body.
case class FsmTransition(from: String, on: String, to: String, run: String)

/**
 * The generic interface for all walker templates.
 * Each template is a self-contained FSM generator that produces the necessary
 * states, routines, and transitions to handle a specific data structure access pattern.
 */
trait WalkerTemplate {
  def getStates: Seq
  def getRoutines: Seq
  def getTransitions: Seq
  def getEvents: Seq = Seq() // Optional custom events needed by this walker
}

// =============================================================================
// ==                        WALKER TEMPLATE LIBRARY                          ==
// =============================================================================

/**
 * BUILDING BLOCK 1: DirectLookupWalker
 * Pattern: Index -> Data
 * Used for simple array-like lookups (e.g., GraphPulse, DASX Vector mode).
 * It takes a base address and element size, calculates the memory address from the meta-tag,
 * and fetches the data in a single step.
 */
class DirectLookupWalker(params: Map) extends WalkerTemplate {
  val baseAddr = params("baseAddr").asInstanceOf[Long]
  val elemSize = params("elemSize").asInstanceOf[Int]

  val s_Default = FsmState("Default")
  val s_Waiting = FsmState("WaitingForData")
  override def getStates = Seq(s_Default, s_Waiting)

  override def getRoutines = Seq(
    FsmRoutine("HandleMiss", s"""new Routine(Seq(
      XAction.AGU_SET_BASE_ADDR,      // AGU = ${baseAddr}L.U
      XAction.AGU_ADD_META_FIELD,   // AGU += meta_tag.asUInt * ${elemSize}
      XAction.MEM_REQ_READ,         // Issue DRAM read at AGU address
      XAction.CTRL_SET_STATE,       // Next state = WaitingForData
      XAction.CTRL_YIELD            // Yield to another coroutine
    ))"""),
    FsmRoutine("ProcessData", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,     // Read DRAM response into internal register
      XAction.MTAG_UPDATE_VALID,    // Mark meta-tag entry as valid
      XAction.DCACHE_WRITE_FROM_REG,// Write data to cache RAM
      XAction.DPATH_RSP_SEND_DATA,  // Send data to the DSA datapath
      XAction.CTRL_FINISH           // End this walk
    ))""")
  )

  override def getTransitions = Seq(
    FsmTransition(s_Default.name, "Miss", s_Waiting.name, "HandleMiss"),
    FsmTransition(s_Waiting.name, "DRAM_Resp_Ready", s_Default.name, "ProcessData")
  )
}

/**
 * BUILDING BLOCK 2: IndirectScanWalker
 * Pattern: Index -> Pointer -> Scan Data Block
 * Used for formats like CSR (e.g., SpArch, Gamma). It performs a two-step lookup:
 * 1. Fetch a pointer from a pointer array.
 * 2. Fetch a block of data using that pointer and scan it.
 */
class IndirectScanWalker(params: Map) extends WalkerTemplate {
  val ptrBase = params("ptrBase").asInstanceOf[Long]
  val idxBase = params("idxBase").asInstanceOf[Long]
  val valBase = params("valBase").asInstanceOf[Long]

  val s_Default = FsmState("Default")
  val s_WaitPtr = FsmState("WaitingForPointer")
  val s_WaitIdx = FsmState("WaitingForIndices")

  override def getStates = Seq(s_Default, s_WaitPtr, s_WaitIdx)

  override def getRoutines = Seq(
    FsmRoutine("FetchPointer", s"""new Routine(Seq(
      XAction.AGU_SET_BASE_ADDR, // AGU = ${ptrBase}L + meta.row * ptr_size
      XAction.MEM_REQ_READ,
      XAction.CTRL_SET_STATE,    // Next state = WaitingForPointer
      XAction.CTRL_YIELD
    ))"""),
    FsmRoutine("FetchIndices", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,  // Read pointer from DRAM response
      XAction.AGU_SET_BASE_ADDR, // AGU = ${idxBase}L + pointer_value
      XAction.MEM_REQ_READ,      // Read the block of column indices
      XAction.CTRL_SET_STATE,    // Next state = WaitingForIndices
      XAction.CTRL_YIELD
    ))"""),
    FsmRoutine("ProcessScanAndFetchValue", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,         // Read index block into internal buffer
      XAction.SCAN_BUFFER_FOR_META_COL, // Hardware scans buffer for meta.col, result is an offset
      XAction.CTRL_JUMP_IF_FOUND,       // Jumps to FetchValue if found
      XAction.CTRL_SIGNAL_MISS,         // If not found, signal a true miss
      XAction.CTRL_FINISH,
      // --- Jump target: FetchValue ---
      XAction.AGU_SET_BASE_ADDR,        // AGU = ${valBase}L + found_offset
      XAction.MEM_REQ_READ,
      XAction.CTRL_SET_STATE,           // Next state = Default (will be handled by ProcessFinalData)
      XAction.CTRL_YIELD
    ))"""),
    FsmRoutine("ProcessFinalData", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,
      XAction.MTAG_UPDATE_VALID,
      XAction.DCACHE_WRITE_FROM_REG,
      XAction.DPATH_RSP_SEND_DATA,
      XAction.CTRL_FINISH
    ))""")
  )

  override def getTransitions = Seq(
    FsmTransition(s_Default.name, "Miss", s_WaitPtr.name, "FetchPointer"),
    FsmTransition(s_WaitPtr.name, "DRAM_Resp_Ready", s_WaitIdx.name, "FetchIndices"),
    FsmTransition(s_WaitIdx.name, "DRAM_Resp_Ready", s_Default.name, "ProcessScanAndFetchValue"),
    FsmTransition(s_Default.name, "DRAM_Resp_Ready", s_Default.name, "ProcessFinalData") // For the final value fetch
  )
}

/**
 * BUILDING BLOCK 3: HashedLookupWalker
 * Pattern: Key -> Hash -> Bucket Index -> [Loop] Pointer Chase -> Data
 * Used for hash tables with collision chaining (e.g., Widx, DASX Hash Map).
 */
class HashedLookupWalker(params: Map) extends WalkerTemplate {
  val hashTableBase = params("hashTableBase").asInstanceOf[Long]
  // val nodeStructLayout = params("nodeStructLayout").asInstanceOf]

  val s_Default = FsmState("Default")
  val s_WaitHead = FsmState("WaitingForBucketHead")
  val s_Traversing = FsmState("TraversingList")

  override def getStates = Seq(s_Default, s_WaitHead, s_Traversing)

  override def getRoutines = Seq(
    FsmRoutine("FetchBucketHead", s"""new Routine(Seq(
      XAction.AGU_HASH_META_KEY,    // AGU = hash(meta.key) % num_buckets
      XAction.AGU_ADD_IMMEDIATE,    // AGU = ${hashTableBase}L + AGU * ptr_size
      XAction.MEM_REQ_READ,         // Fetch head pointer of the linked list
      XAction.CTRL_SET_STATE,       // Next state = WaitingForBucketHead
      XAction.CTRL_YIELD
    ))"""),
    FsmRoutine("ProcessNode", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,     // Read node data from DRAM
      XAction.CMP_NODE_KEY,         // Compare node's key with meta.key
      XAction.CTRL_JUMP_IF_MATCH,   // Jumps to KeyFound routine if they match
      // Key did not match, check if there's a next pointer
      XAction.CMP_NEXT_POINTER_NULL,// Checks if node.next is NULL
      XAction.CTRL_JUMP_IF_NULL,    // Jumps to KeyNotFound routine if NULL
      // There is a next pointer, so fetch the next node in the chain
      XAction.AGU_SET_NEXT_POINTER, // AGU = node.next_pointer
      XAction.MEM_REQ_READ,
      XAction.CTRL_SET_STATE,       // State remains TraversingList
      XAction.CTRL_YIELD,
      // --- Jump Target: KeyFound ---
      XAction.REG_LOAD_PAYLOAD,     // Load payload from current node data
      XAction.MTAG_UPDATE_VALID,
      XAction.DCACHE_WRITE_FROM_REG,
      XAction.DPATH_RSP_SEND_DATA,
      XAction.CTRL_FINISH,
      // --- Jump Target: KeyNotFound ---
      XAction.CTRL_SIGNAL_MISS,     // Signal a true miss to the system
      XAction.CTRL_FINISH
    ))""")
  )

  override def getTransitions = Seq(
    FsmTransition(s_Default.name, "Miss", s_WaitHead.name, "FetchBucketHead"),
    FsmTransition(s_WaitHead.name, "DRAM_Resp_Ready", s_Traversing.name, "ProcessNode"),
    FsmTransition(s_Traversing.name, "DRAM_Resp_Ready", s_Traversing.name, "ProcessNode") // Loop on this state
  )
}

/**
 * BUILDING BLOCK 4: GraphAggregationWalker
 * Pattern: NodeID -> Neighbor List -> [Loop] (NeighborID -> Neighbor Feature) -> Accumulate
 * Used for GNN feature aggregation.
 */
class GraphAggregationWalker(params: Map) extends WalkerTemplate {
  val adjPtrBase = params("adjPtrBase").asInstanceOf[Long]
  val adjListBase = params("adjListBase").asInstanceOf[Long]
  val featureBase = params("featureBase").asInstanceOf[Long]
  val featureSize = params("featureSize").asInstanceOf[Int]

  val s_Default = FsmState("Default")
  val s_WaitAdjPtr = FsmState("WaitingForAdjPtr")
  val s_WaitNeighbors = FsmState("WaitingForNeighbors")
  val s_Aggregating = FsmState("Aggregating")

  override def getStates = Seq(s_Default, s_WaitAdjPtr, s_WaitNeighbors, s_Aggregating)
  override def getEvents = Seq("AGGREGATION_DONE")

  override def getRoutines = Seq(
    FsmRoutine("FetchAdjPtr", s"""new Routine(Seq(
      XAction.AGU_SET_BASE_ADDR,    // AGU = ${adjPtrBase}L + meta.nodeID * ptr_size
      XAction.MEM_REQ_READ,
      XAction.CTRL_SET_STATE,       // Next state = WaitingForAdjPtr
      XAction.CTRL_YIELD
    ))"""),
    FsmRoutine("FetchNeighborList", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,     // Read pointer to neighbor list
      XAction.AGU_SET_BASE_ADDR,    // AGU = ${adjListBase}L + pointer_value
      XAction.MEM_REQ_READ,         // Read the list of neighbor IDs
      XAction.CTRL_SET_STATE,       // Next state = WaitingForNeighbors
      XAction.CTRL_YIELD
    ))"""),
    FsmRoutine("StartAggregation", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,     // Read neighbor list into internal buffer
      XAction.REG_SET_IMMEDIATE,    // Initialize accumulator register to zero
      XAction.CTRL_SET_STATE,       // Next state = Aggregating
      XAction.CTRL_JUMP_ROUTINE     // Immediately jump to start the first fetch
    ))"""),
    FsmRoutine("AggregateAndFetchNext", s"""new Routine(Seq(
      // This routine is triggered on DRAM_Resp_Ready while in Aggregating state
      XAction.REG_READ_MEM_RSP,     // Read neighbor's feature vector
      XAction.REG_ACCUMULATE,       // Add feature vector to accumulator
      // Check if neighbor list is empty and jump if done
      XAction.CTRL_JUMP_IF_EMPTY,   // Jumps to FinalizeAggregation
      // Not done, fetch next neighbor's features
      XAction.AGU_POP_NEIGHBOR_ID,  // AGU = pop from neighbor list buffer
      XAction.AGU_ADD_IMMEDIATE,    // AGU = ${featureBase}L + AGU * ${featureSize}
      XAction.MEM_REQ_READ,
      XAction.CTRL_YIELD            // State remains Aggregating
    ))"""),
    FsmRoutine("FinalizeAggregation", s"""new Routine(Seq(
      XAction.MTAG_UPDATE_VALID,
      XAction.DCACHE_WRITE_FROM_REG,// Write final accumulator value to cache
      XAction.DPATH_RSP_SEND_DATA,
      XAction.CTRL_SET_EVENT,       // Signal AGGREGATION_DONE
      XAction.CTRL_FINISH
    ))""")
  )

  override def getTransitions = Seq(
    FsmTransition(s_Default.name, "Miss", s_WaitAdjPtr.name, "FetchAdjPtr"),
    FsmTransition(s_WaitAdjPtr.name, "DRAM_Resp_Ready", s_WaitNeighbors.name, "FetchNeighborList"),
    FsmTransition(s_WaitNeighbors.name, "DRAM_Resp_Ready", s_Aggregating.name, "StartAggregation"),
    FsmTransition(s_Aggregating.name, "DRAM_Resp_Ready", s_Aggregating.name, "AggregateAndFetchNext"),
    FsmTransition(s_Aggregating.name, "AGGREGATION_DONE", s_Default.name, "default")
  )
}

/**
 * BUILDING BLOCK 5: StructuredGridWalker
 * Pattern: (x, y, z) Coordinates -> Data & Neighbor Data
 * Used for stencil computations in scientific simulations or image processing.
 */
class StructuredGridWalker(params: Map) extends WalkerTemplate {
  val gridBase = params("gridBase").asInstanceOf[Long]
  val dimensions = params("dimensions").asInstanceOf[(Int, Int, Int)]
  val stencilShape = params("stencilShape").asInstanceOf]

  val s_Default = FsmState("Default")
  val s_Fetching = FsmState("FetchingPoints")

  override def getStates = Seq(s_Default, s_Fetching)
  override def getEvents = Seq("ALL_POINTS_RECEIVED")

  override def getRoutines = Seq(
    FsmRoutine("FetchAllPoints", s"""new Routine(Seq(
      // This routine issues multiple reads, one for each point in the stencil.
      // The coroutine model handles the concurrent requests.
      ${
        stencilShape.map { case (dx, dy, dz) =>
          s"""
          // Calculate address for offset (${dx}, ${dy}, ${dz})
          XAction.AGU_SET_BASE_ADDR,      // AGU = ${gridBase}L
          XAction.AGU_ADD_STENCIL_OFFSET, // AGU += address_of(meta.xyz + offset)
          XAction.MEM_REQ_READ,
          XAction.CTRL_YIELD              // Yield after each request
          """
        }.mkString(",\n")
      }
      ,XAction.CTRL_SET_STATE       // Next state = FetchingPoints
    ))"""),
    FsmRoutine("ProcessAllPoints", s"""new Routine(Seq(
      // This routine is called for each DRAM_Resp_Ready.
      // It needs an internal counter to know when all points have arrived.
      XAction.REG_READ_MEM_RSP,     // Read a point's data
      XAction.REG_STORE_IN_BUFFER,  // Store it in a temporary buffer
      XAction.REG_DECREMENT_COUNTER,// Decrement outstanding request counter
      XAction.CTRL_JUMP_IF_NOT_ZERO,// Jumps to end if counter is not zero
      // All points have arrived, finalize the operation
      XAction.MTAG_UPDATE_VALID,
      XAction.DCACHE_WRITE_BUFFER,  // Write the collected stencil data to cache
      XAction.DPATH_RSP_SEND_DATA,
      XAction.CTRL_SET_EVENT,       // Signal ALL_POINTS_RECEIVED
      XAction.CTRL_FINISH
    ))""")
  )

  override def getTransitions = Seq(
    FsmTransition(s_Default.name, "Miss", s_Fetching.name, "FetchAllPoints"),
    FsmTransition(s_Fetching.name, "DRAM_Resp_Ready", s_Fetching.name, "ProcessAllPoints"),
    FsmTransition(s_Fetching.name, "ALL_POINTS_RECEIVED", s_Default.name, "default")
  )
}

/**
 * BUILDING BLOCK 6: TreeTraversalWalker
 * Pattern: Key -> Root Node -> [Loop] (Compare Key & Follow Child Pointer) -> Leaf Node -> Data
 * Used for B-Trees or other search trees (e.g., Database Accelerators, Ray Tracing).
 */
class TreeTraversalWalker(params: Map) extends WalkerTemplate {
  val rootPtr = params("rootPtr").asInstanceOf[Long]

  val s_Default = FsmState("Default")
  val s_Traversing = FsmState("TraversingNode")

  override def getStates = Seq(s_Default, s_Traversing)

  override def getRoutines = Seq(
    FsmRoutine("FetchRoot", s"""new Routine(Seq(
      XAction.AGU_SET_IMMEDIATE,    // AGU = ${rootPtr}L
      XAction.MEM_REQ_READ,
      XAction.CTRL_SET_STATE,       // Next state = TraversingNode
      XAction.CTRL_YIELD
    ))"""),
    FsmRoutine("ProcessNode", s"""new Routine(Seq(
      XAction.REG_READ_MEM_RSP,     // Read tree node data
      XAction.TREE_FIND_CHILD_PTR,  // Hardware logic compares keys in the node with meta.key and finds the next child pointer.
      XAction.CTRL_JUMP_IF_LEAF,    // Jumps to FoundLeaf if the correct data is in this node
      // It's an internal node, fetch the next child node
      XAction.AGU_SET_CHILD_POINTER,// AGU = child_pointer_from_above_action
      XAction.MEM_REQ_READ,
      XAction.CTRL_YIELD,           // State remains TraversingNode
      // --- Jump Target: FoundLeaf ---
      XAction.REG_LOAD_PAYLOAD,     // Load payload from the leaf node
      XAction.MTAG_UPDATE_VALID,
      XAction.DCACHE_WRITE_FROM_REG,
      XAction.DPATH_RSP_SEND_DATA,
      XAction.CTRL_FINISH
    ))""")
  )

  override def getTransitions = Seq(
    FsmTransition(s_Default.name, "Miss", s_Traversing.name, "FetchRoot"),
    FsmTransition(s_Traversing.name, "DRAM_Resp_Ready", s_Traversing.name, "ProcessNode") // Loop
  )
}

/**
 * COMPOSITION BLOCK: CompositeWalker
 * Enables chaining multiple walker templates together to handle nested data structures.
 */
class CompositeWalker(val walkers: Seq) extends WalkerTemplate {
  // This walker composes the FSMs of its children walkers by concatenating their definitions.
  override def getStates: Seq = walkers.flatMap(_.getStates).distinct
  override def getRoutines: Seq = walkers.flatMap(_.getRoutines).distinct
  override def getEvents: Seq = walkers.flatMap(_.getEvents).distinct

  override def getTransitions: Seq = {
    // Composition yet to be finalised
    walkers.flatMap(_.getTransitions).distinct
  }
}