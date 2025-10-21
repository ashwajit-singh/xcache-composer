package xcache.core

import chisel3._
import chisel3.util._

/**
 * Defines the low-level micro-operations (X-Actions) the controller's
 * Action Executor can execute. Each of these is a single-cycle hardware operation.
 * This enumeration forms the instruction set for the programmable walker.
 */
object XAction extends ChiselEnum {
  // Address Generation Unit (AGU) Actions
  val AGU_SET_BASE_ADDR, AGU_ADD_META_FIELD, AGU_ADD_IMMEDIATE, AGU_HASH_META_KEY,
  AGU_SET_NEXT_POINTER, AGU_POP_NEIGHBOR_ID, AGU_ADD_STENCIL_OFFSET, AGU_SET_CHILD_POINTER = Value

  // Memory Request Queue Actions
  val MEM_REQ_READ, MEM_REQ_WRITE = Value

  // Datapath Response Queue Actions
  val DPATH_RSP_SEND_DATA = Value

  // Internal State/Register Actions
  val REG_READ_MEM_RSP, REG_SET_IMMEDIATE, REG_ACCUMULATE, REG_STORE_IN_BUFFER,
  REG_DECREMENT_COUNTER, REG_LOAD_PAYLOAD = Value

  // Meta-Tag Array Actions
  val MTAG_ALLOCATE, MTAG_UPDATE_VALID = Value

  // Data RAM Actions
  val DCACHE_WRITE_FROM_REG, DCACHE_WRITE_BUFFER = Value
  
  // Specialized Comparison/Search Actions for different walkers
  val SCAN_BUFFER_FOR_META_COL, CMP_NODE_KEY, CMP_NEXT_POINTER_NULL, TREE_FIND_CHILD_PTR = Value

  // Control Flow Actions
  val CTRL_SET_STATE, CTRL_YIELD, CTRL_FINISH, CTRL_SET_EVENT,
  CTRL_JUMP_IF_FOUND, CTRL_JUMP_IF_MATCH, CTRL_JUMP_IF_NULL,
  CTRL_JUMP_IF_LEAF, CTRL_JUMP_IF_NOT_ZERO, CTRL_JUMP_ROUTINE,
  CTRL_SIGNAL_MISS = Value
}

/**
 * A Routine is a sequence of X-Actions. This class definition is the target
 * for our code generation. The generator will create objects of this class.
 */
class Routine(val actions: Seq[Value])