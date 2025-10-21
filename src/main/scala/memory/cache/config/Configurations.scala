package xcache.config

import chisel3._
import xcache.framework._

/**
 * A generic configuration class for an X-Cache instance.
 * @param cacheSize Total size of the cache in bytes.
 * @param associativity The associativity of the cache.
 * @param metaTag A Chisel Bundle defining the meta-tag structure.
 * @param walker The WalkerTemplate that defines the controller's FSM.
 */
class XCacheConfig(
  val cacheSize: Int,
  val associativity: Int,
  val metaTag: Bundle,
  val walker: WalkerTemplate
)

// =============================================================================
// ==                       USER CONFIGURATIONS                             ==
// == Define your DSA-specific caches by creating an object and configuring ==
// == a meta-tag and a walker template below.                             ==
// =============================================================================

/**
 * Example 1: A cache for a GNN Accelerator.
 * This uses the GraphAggregationWalker to handle the complex feature gathering process.
 */
object GNNConfig {
  // Define the meta-tag for the GNN. The accelerator will request data using a nodeID.
  class GNNMetaTag extends Bundle { val nodeID = UInt(32.W) }

  // Instantiate the GraphAggregationWalker with the memory layout of the graph data.
  val walker = new GraphAggregationWalker(Map(
    "adjPtrBase"  -> 0x10000000L, // Base address of the adjacency list pointer array
    "adjListBase" -> 0x20000000L, // Base address of the adjacency lists themselves
    "featureBase" -> 0x40000000L, // Base address of the node feature matrix
    "featureSize" -> 256          // Size of each feature vector in bytes
  ))

  // Define the complete X-Cache configuration.
  val config = new XCacheConfig(
    cacheSize     = 65536, // 64 KB
    associativity = 8,
    metaTag       = new GNNMetaTag(),
    walker        = walker
  )
}

/**
 * Example 2: A cache for a DSA processing a nested data structure.
 * This demonstrates composition for a structure like: vector<map<string, int>>
 * The access is `my_vec[i]["key"]`.
 */
object CompositeConfig {
  // The meta-tag contains all necessary indices for the nested access.
  class NestedMetaTag extends Bundle {
    val vecIndex = UInt(16.W)
    val mapKey   = UInt(64.W) // Assuming string key is pre-hashed to a 64-bit integer
  }

  // Define a composite walker by creating a sequence of templates.
  // The generator will chain these FSMs together.
  val walker = new CompositeWalker(Seq(
    // Step 1: Use vecIndex to find the pointer to the correct map object.
    new DirectLookupWalker(Map(
      "baseAddr" -> 0x80000000L, // Base address of the vector of map pointers
      "elemSize" -> 8            // Each element is a 64-bit pointer
    )),
    // Step 2: Use mapKey to traverse the hash map.
    // A full implementation would pass the pointer from Step 1 to this walker.
    new HashedLookupWalker(Map(
      "hashTableBase" -> 0x90000000L // Placeholder base address
    ))
  ))

  // Define the complete X-Cache configuration.
  val config = new XCacheConfig(
    cacheSize = 16384, // 16 KB
    associativity = 4,
    metaTag   = new NestedMetaTag(),
    walker    = walker
  )
}